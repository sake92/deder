package ba.sake.deder.client.cli;

import java.io.*;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.file.*;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import ba.sake.deder.client.DederClient;
import io.avaje.jsonb.Jsonb;
import io.avaje.jsonb.JsonType;

public class DederCliClient implements DederClient {

    private final Consumer<String> logger;
    private final String[] args;
    private Thread writeThread;
    private Thread readThread;

    private final AtomicBoolean running = new AtomicBoolean(true);
    private BlockingQueue<ClientMessage> clientMessages;
    private String requestId;
    private final boolean doctorClientChecksFailed;
    private volatile DederCliClientSocketReader socketReader;

    public DederCliClient(Consumer<String> logger, String[] args) {
        this(logger, args, false);
    }

    public DederCliClient(Consumer<String> logger, String[] args, boolean doctorClientChecksFailed) {
        this.logger = logger;
        this.args = args;
        this.doctorClientChecksFailed = doctorClientChecksFailed;
    }

    // keep in sync with the switch in start()
    static final java.util.List<String> COMMANDS = java.util.List.of(
            "version", "clean", "modules", "tasks", "plugins", "plan", "exec", "shutdown", "tool", "doctor",
            "import", "new", "complete", "help", "bsp", "api");

    /** Error message for an unknown argument of the commands that take none, or null. */
    public static String unexpectedArgumentError(String[] args) {
        if (args.length == 0 || !(args[0].equals("version") || args[0].equals("doctor"))) return null;
        for (var i = 1; i < args.length; i++) {
            if (!java.util.List.of("--help", "-h", "--no-color").contains(args[i])) {
                return "Unknown argument '" + args[i] + "' for '" + args[0] + "'.";
            }
        }
        return null;
    }

    /** Error message for an unknown command (with a suggestion when one is close), or null if the command is known. */
    public static String unknownCommandError(String command) {
        if (COMMANDS.contains(command) || command.equals("--help") || command.equals("-h")) {
            return null;
        }
        var closest = COMMANDS.stream()
                .min(java.util.Comparator.comparingInt(c -> editDistance(c, command)))
                .filter(c -> editDistance(c, command) <= 2);
        var suggestion = closest.map(c -> " Did you mean '" + c + "'?").orElse("");
        if (closest.isEmpty() && command.matches("[a-zA-Z]+")) {
            suggestion = " If it is a task, run 'deder exec -t " + command + "'.";
        }
        return "Unknown command '" + command + "'." + suggestion + " Run 'deder help' to see available commands.";
    }

    private static int editDistance(String a, String b) {
        var prev = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            var curr = new int[b.length() + 1];
            curr[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                var cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            prev = curr;
        }
        return prev[b.length()];
    }

    /** Disables colors when stdout isn't a terminal (redirected to a file/pipe), unless FORCE_COLOR is set.
     * Passed as a leading option, so it is never taken as a task argument. */
    private static String[] execArgs(String[] args) {
        var envForcesColor = System.getenv("FORCE_COLOR") != null;
        if (envForcesColor || isTerminal() || java.util.Arrays.asList(args).contains("--no-color")) {
            return args;
        }
        var result = new String[args.length + 1];
        result[0] = "--no-color";
        System.arraycopy(args, 0, result, 1, args.length);
        return result;
    }

    /** The env vars sent with a command. Except for exec, NO_COLOR is added when stdout isn't a terminal (and
     * FORCE_COLOR isn't set), so the server renders plain text. Exec gets --no-color instead: its env vars also
     * reach the processes it runs, which shouldn't lose their colors. */
    private static Map<String, String> commandEnv(String command) {
        var env = System.getenv();
        if (command.equals("exec") || env.containsKey("NO_COLOR") || env.containsKey("FORCE_COLOR") || isTerminal()) {
            return env;
        }
        var plainEnv = new HashMap<>(env);
        plainEnv.put("NO_COLOR", "1");
        return plainEnv;
    }

    private static boolean isTerminal() {
        var console = System.console();
        if (console == null) {
            return false; // JDK < 22: no console when stdin/stdout are redirected
        }
        try {
            // JDK 22+ returns a Console also when redirected, Console.isTerminal() tells the difference
            return (boolean) java.io.Console.class.getMethod("isTerminal").invoke(console);
        } catch (ReflectiveOperationException e) {
            return true;
        }
    }

    public static String clientVersion() {
        try (var stream = DederCliClient.class.getResourceAsStream("/ba/sake/deder/client/version.properties")) {
            if (stream != null) {
                var props = new java.util.Properties();
                props.load(stream);
                return props.getProperty("version", "unknown");
            }
        } catch (IOException e) {
            // ignore
        }
        return "unknown";
    }

    @Override
    public void start() throws Exception {
        running.set(true);
        requestId = UUID.randomUUID().toString();
        clientMessages = new LinkedBlockingQueue<>();
        var socketPath = Path.of(".deder/server-cli.sock");
        var address = UnixDomainSocketAddress.of(socketPath);
        try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.connect(address);
            var os = Channels.newOutputStream(channel);
            var is = Channels.newInputStream(channel);
            var jsonb = Jsonb.builder().build();
            var clientMessageType = jsonb.type(ClientMessage.class);
            var serverMessageType = jsonb.type(ServerMessage.class);
            var writeRunner = new DederCliClientSocketWriter(logger, running, os, clientMessages, clientMessageType);
            var readRunner = new DederCliClientSocketReader(logger, running, is, serverMessageType,
                    args.length > 0 && args[0].equals("exec"));
            socketReader = readRunner;
            readThread = Thread.ofVirtual().name("DederCliClientSocketReader").start(readRunner);
            writeThread = Thread.ofVirtual().name("DederCliClientSocketWriter").start(writeRunner);
            ClientMessage message;
            if (args.length > 0) {
                var leftoverArgs = new String[args.length - 1];
                System.arraycopy(args, 1, leftoverArgs, 0, args.length - 1);
                var env = commandEnv(args[0]);
                message = switch (args[0]) {
                    case "version" -> {
                        // printed locally, so it shows even when the server fails to start
                        var version = clientVersion();
                        System.out.println("Client version: " + version);
                        yield new ClientMessage.Version(env);
                    }
                    case "clean" -> new ClientMessage.Clean(leftoverArgs, env);
                    case "modules" -> new ClientMessage.Modules(leftoverArgs, env);
                    case "tasks" -> new ClientMessage.Tasks(leftoverArgs, env);
                    case "plugins" -> new ClientMessage.Plugins(leftoverArgs, env);
                    case "plan" -> new ClientMessage.Plan(leftoverArgs, env);
                    case "exec" -> new ClientMessage.Exec(requestId, execArgs(leftoverArgs), env);
                    case "shutdown" -> new ClientMessage.Shutdown(env);
                    case "tool" -> new ClientMessage.Tool(leftoverArgs, env);
                    case "doctor" -> new ClientMessage.Doctor(leftoverArgs, clientVersion(), doctorClientChecksFailed, env);
                    case "import" -> new ClientMessage.Import(leftoverArgs, env);
                    case "complete" -> new ClientMessage.Complete(leftoverArgs, env);
                    case "help", "--help", "-h" -> new ClientMessage.Help(leftoverArgs, env);
                    default -> new ClientMessage.Help(args, env);
                };
            } else {
                message = new ClientMessage.Help(args, commandEnv("help"));
            }
            clientMessages.add(message);
            readThread.join();
            writeThread.join();
            logger.accept("Server disconnected");
            if (readRunner.isConnectionLost()) {
                System.err.println("The Deder server stopped before the command finished, so its result is unknown. " +
                        "If you didn't stop it, see .deder/logs/server.log");
                System.exit(1);
            }
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    /** True while the TUI dashboard runs: Ctrl+C reaches it too, and it decides whether to quit. It doesn't when
     * Ctrl+C is meant for an app that it runs in the terminal. The client exits when the dashboard does. */
    public boolean toolHandlesInterrupt() {
        var reader = socketReader;
        return args.length > 1 && args[0].equals("tool") && args[1].equals("tui")
                && reader != null && reader.isSubprocessRunning();
    }

    @Override
    public void stop(boolean isCancel) throws Exception {
        if (isCancel) {
            logger.accept("Cancel requested, sending cancel message to server...");
            clientMessages.add(new ClientMessage.Cancel(requestId, System.getenv()));
            // wait a bit for the message to be sent
            int maxWaitMs = 500;
            int waitedMs = 0;
            while (!clientMessages.isEmpty() && waitedMs < maxWaitMs) {
                Thread.sleep(50);
                waitedMs += 50;
            }
            Thread.sleep(200); // wait a bit for server's response
        }
        // logger.accept("Setting running to false, stopping client threads...");
        running.set(false);
        if (writeThread != null) {
            //    writeThread.interrupt();
            writeThread.join(1000);
        }
        if (readThread != null) {
            readThread.interrupt();
            readThread.join(1000);
        }
    }
}
