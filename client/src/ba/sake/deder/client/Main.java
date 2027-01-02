package ba.sake.deder.client;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

import sun.misc.Signal;
import ba.sake.deder.client.cli.Completion;
import ba.sake.deder.client.cli.DederCliClient;
import ba.sake.deder.client.bsp.BspConfig;
import ba.sake.deder.client.bsp.DederBspProxyClient;

/*
 * Main entry point for Deder clients.
 * - never use System.out coz BSP talks to this via stdin/stdout
 * - for BSP client we keep trying to reconect to server indefinitely,
 * because server might be restarting, or shut down due to inactivity
 * - for CLI client we try to reconect for max 10 seconds, then give up
 */
public class Main {

    private static Path logFile;

    private static final String DOCTOR_HELP = """
            Diagnose common problems with the Deder setup of this project.

            Client checks (no server needed): java on PATH, deder.pkl, .deder/server.properties,
            server process/socket state, .bsp/ config.
            Server checks (starts the server if needed): server JVM, client/server versions,
            deder.pkl evaluation, plugin loading, BSP setup.

            Exits with 1 if any check fails.""";

    DederClient client;

    public static void main(String[] args) throws Exception {
        var main = new Main();
        main.start(args);
    }

    private void start(String[] args) throws Exception {
        Signal.handle(new Signal("INT"), signal -> {
            if (client instanceof DederCliClient cliClient && cliClient.toolHandlesInterrupt()) {
                return;
            }
            try {
                if (client != null) {
                    client.stop(true);
                }
            } catch (Exception e) {
                try {
                    log("Error occurred while stopping client: " + e.getMessage());
                } catch (Exception ex) {
                    // ignore, let the process exit
                }
            }
            System.exit(130);
        });

        // before creating .deder/ or starting a server, which would otherwise happen in the wrong directory
        // fail fast on typos, without starting/connecting to the server or creating .deder/
        if (args.length > 0 && !(args.length == 1 && (args[0].equals("bsp") || args[0].equals("api")))) {
            var unknownCommandError = DederCliClient.unknownCommandError(args[0]);
            if (unknownCommandError != null) {
                System.err.println(unknownCommandError);
                System.exit(1);
            }
        }
        var unexpectedArgumentError = DederCliClient.unexpectedArgumentError(args);
        if (unexpectedArgumentError != null) {
            System.err.println(unexpectedArgumentError);
            System.exit(1);
        }
        // `help -c nope`, also outside a project
        if (args.length == 3 && args[0].equals("help") && (args[1].equals("-c") || args[1].equals("--command"))) {
            var unknownCommandError = DederCliClient.unknownCommandError(args[2]);
            if (unknownCommandError != null) {
                System.err.println(unknownCommandError);
                System.exit(1);
            }
        }
        // creates a new project in a subdirectory, no server or .deder/ needed
        if (args.length > 0 && args[0].equals("new")) {
            System.exit(NewProject.run(Arrays.asList(args).subList(1, args.length)));
        }
        if (args.length > 0 && args[0].equals("shutdown")) {
            var exitCode = ShutdownCommand.handleLocally(Arrays.asList(args).subList(1, args.length));
            if (exitCode != null) System.exit(exitCode);
        }
        var inProject = Files.isRegularFile(Path.of("deder.pkl"));
        if (args.length > 0 && args[0].equals("complete")) {
            var completion = Completion.handleLocally(Arrays.asList(args).subList(1, args.length), inProject);
            if (completion != null) {
                var out = completion.exitCode() == 0 ? System.out : System.err;
                out.print(completion.output().endsWith("\n") ? completion.output() : completion.output() + "\n");
                out.flush();
                System.exit(completion.exitCode());
            }
        }
        if (!inProject && answeredWithoutProject(args)) {
            return;
        }
        var noProjectError = noProjectError(args);
        if (noProjectError != null) {
            System.err.println(noProjectError);
            System.exit(1);
        }

        var thisProcess = ProcessHandle.current();
        var parentProcess = thisProcess.parent();
        var isBspClient = args.length == 1 && args[0].equals("bsp");
        var isApiClient = args.length == 1 && args[0].equals("api");
        var logFileName = isBspClient ? "bsp-client" : isApiClient ? "api-client" : "cli-client";
        var timestamp = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString().replaceAll("[^0-9]", "-");
        logFile = Path.of(".deder/logs/client/" + logFileName + "_" + timestamp + "_" + thisProcess.pid() + ".log");
        Files.createDirectories(logFile.getParent());
        Files.createFile(logFile);

        var serverProps = loadServerProperties();

        if (args.length == 2 && args[0].equals("bsp") && args[1].equals("install")) {
            writeBspInstallScript(thisProcess, serverProps);
            return;
        }

        log("Deder client starting...");
        log("Deder client type: " + (isBspClient ? "BSP" : isApiClient ? "API" : "CLI"));
        log("Arguments: " + String.join(" ", args));
        log("PID: " + thisProcess.pid());
        parentProcess.ifPresentOrElse(pp -> {
            log("Parent PID: " + pp.pid());
            // only the executable, the full command line can contain secrets (e.g. `TOKEN=.. deder ..` in a script)
            pp.info().command().ifPresent(cmd -> log("Parent Command: " + cmd));
        }, () -> log("No parent process"));

        var doctorClientChecksFailed = false;
        if (args.length > 0 && args[0].equals("doctor")) {
            if (args.length > 1 && (args[1].equals("--help") || args[1].equals("-h"))) {
                System.out.println(DOCTOR_HELP);
                return;
            }
            var doctor = new Doctor(this::log, serverProps);
            var checks = doctor.runChecks(DederCliClient.clientVersion());
            System.out.println("Client checks:");
            System.out.print(Doctor.render(checks));
            doctorClientChecksFailed = doctor.hasFailures();
            // starting a server would fail (or hang until maxConnectSeconds) with these problems
            if (doctorClientChecksFailed && doctor.serverState() != Doctor.ServerState.RUNNING) {
                System.out.println();
                System.out.println("Skipping server checks, fix the problems above first.");
                System.exit(1);
            }
            System.out.println();
        }

        var maxConnectDuration = java.time.Duration.ofSeconds(
                Integer.parseInt(serverProps.getProperty("maxConnectSeconds", "30")));
        // not for BSP and API clients: a restart would drop the connections of the others
        if (!isBspClient && !isApiClient && args.length > 0 && !NO_VERSION_CHECK_COMMANDS.contains(args[0])) {
            try {
                new ServerVersionCheck(this::log, serverProps)
                        .restartIfChanged(() -> launchServer(false, serverProps, maxConnectDuration));
            } catch (IOException e) {
                log("Could not restart the server: " + e);
                System.err.println("Could not restart the server: " + e.getMessage());
                System.exit(1);
            }
        }

        client = isBspClient ? new DederBspProxyClient(logFile)
                : isApiClient ? new ba.sake.deder.client.api.DederApiProxyClient(logFile)
                : new DederCliClient(this::log, args, doctorClientChecksFailed);

        try {
            client.start();
        } catch (Exception e) {
            if (args.length > 0 && args[0].equals("shutdown")) {
                shutdownDisconnectedServer();
                return;
            }
            // the timer starts AFTER server process is launched, not before
            Instant startedConnectingAt;
            try {
                startedConnectingAt = startServer(isBspClient, isApiClient, serverProps, maxConnectDuration);
            } catch (IOException startError) {
                log("Could not start the server: " + startError);
                System.err.println("Could not start the server: " + startError.getMessage());
                System.exit(1);
                return;
            }
            var connected = false;
            while (!connected && java.time.Duration.between(startedConnectingAt, Instant.now()).getSeconds() 
                    < maxConnectDuration.getSeconds()) {
                try {
                    var sleepMillis = isBspClient ? 1000 : 100;
                    Thread.sleep(sleepMillis);
                    log("Attempting to reconnect to server...");
                    client.stop(false);
                    client.start();
                    connected = true;
                } catch (Exception ex) {
                    log("Error occurred while restarting client: " + ex.getMessage());
                }
            }
            if (!connected) {
                var msg = "Failed to connect to Deder server after " + maxConnectDuration.getSeconds() 
                        + " seconds. Please check logs for details:";
                log(msg);
                System.err.println(msg);
                System.err.println(logFile.toAbsolutePath());
                System.exit(1);
            }
        }
    }

    /** Commands that work without a deder.pkl in the current directory (e.g. import creates one). */
    private static final List<String> NO_PROJECT_COMMANDS = List.of("shutdown", "doctor", "import");

    /** Commands that never restart the server because of a version change: doctor reports it instead, and completion
     * must not print or download anything. */
    private static final List<String> NO_VERSION_CHECK_COMMANDS = List.of("shutdown", "doctor", "complete");

    // keep in sync with the server's help (CliClientMessageHandler.handleHelp), shown inside a project
    private static final String GENERAL_HELP = """
            Deder Build Tool Help:

            Available commands:
              version                 Show client and server versions
              modules [options]       List modules
              tasks [options]         List tasks
              plugins [options]       List configured plugins
              plan [options]          Show execution plan for a task
              exec [options]          Execute a task
              clean [options]         Clean modules
              bsp install             Generate BSP configuration for this project
              bsp                     Start BSP server for this project
              api                     Connect stdin/stdout to the Deder Tooling Protocol (JSON-RPC, one message per line)
              new <name> [options]    Create a new project from a template
              import [options]        Import from other build tool
              complete [options]      Generate shell completion script
              tool [options]          Launch a server-level tool
              doctor                  Diagnose common setup problems
              shutdown [options]      Shutdown the server (--all: servers of all projects)

            Use help -c <command> for more details about each command.""";

    /** Answers `version` and `help` locally when there is no project, instead of starting a server in this directory.
     * Returns false if the command needs to go on. */
    private static boolean answeredWithoutProject(String[] args) {
        if (args.length == 0) return false;
        var noServerNote = "No deder.pkl in " + Path.of("").toAbsolutePath() + ", server not started.";
        switch (args[0]) {
            case "version" -> {
                System.out.println("Client version: " + DederCliClient.clientVersion());
                System.err.println(noServerNote);
                return true;
            }
            case "help", "--help", "-h" -> {
                System.out.println(GENERAL_HELP);
                if (args.length > 1) {
                    System.err.println();
                    System.err.println("Detailed command help comes from the server: run it in a Deder project.");
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /** Error for a command that needs a project, run where there is no deder.pkl; null if it can run. */
    static String noProjectError(String[] args) {
        if (Files.isRegularFile(Path.of("deder.pkl"))) return null;
        if (args.length > 0 && NO_PROJECT_COMMANDS.contains(args[0])) return null;
        var cwd = Path.of("").toAbsolutePath();
        for (var dir = cwd.getParent(); dir != null; dir = dir.getParent()) {
            if (Files.isRegularFile(dir.resolve("deder.pkl"))) {
                return "No deder.pkl in " + cwd + "\nThe project root is " + dir
                        + ", run deder from there (cd " + cwd.relativize(dir) + ").";
            }
        }
        return "No deder.pkl in " + cwd + " or any parent directory.\n"
                + "Run 'deder new my-app' to create a project, or 'deder import' to import an sbt, Maven or Scala CLI project.";
    }

    private void shutdownDisconnectedServer() throws Exception {
        var lock = Path.of(".deder/server.lock");
        if (!Files.exists(lock)) {
            System.err.println("No server lock for this project.");
            return;
        }
        var pid = Long.parseLong(Files.readString(lock).trim());
        var process = ProcessHandle.of(pid);
        if (process.isEmpty()) {
            System.err.println("Recorded Deder server has exited.");
            return;
        }
        var server = process.get();
        var root = ShutdownCommand.serverRoot(server);
        if (root.isEmpty() || !Files.isSameFile(root.get(), Path.of("."))) {
            throw new IOException("Cannot verify that PID " + pid + " is this project's Deder server.");
        }
        if (!server.destroy() && server.isAlive()) {
            throw new IOException("Failed to terminate Deder server " + pid);
        }
        server.onExit().get(30, TimeUnit.SECONDS);
    }

    private Properties loadServerProperties() {
        var serverProps = new Properties();
        var propFileName = Paths.get(".deder/server.properties");
        if (Files.exists(propFileName) && Files.isRegularFile(propFileName)) {
            try (var inputStream = new FileInputStream(propFileName.toFile())) {
                serverProps.load(inputStream);
            } catch (IOException e) {
                // ignore - use empty properties
            }
        }
        return serverProps;
    }

    /** Starts the server, unless another client just did. Returns when connecting to it started. */
    private Instant startServer(boolean isBspClient, boolean isApiClient, Properties serverProps,
            java.time.Duration maxConnectDuration) throws Exception {
        try (var lock = ServerVersionCheck.StartLock.acquire(this::log)) {
            // A BSP or API client that didn't wait has no socket to connect to although the server runs (e.g. BSP is
            // disabled): starting another server then fails right away, with an explanation.
            var startedByOther = lock.waited || !(isBspClient || isApiClient);
            if (startedByOther && ServerVersionCheck.canConnect(ServerVersionCheck.CLI_SOCKET)) {
                log("Another client started the server.");
                return Instant.now();
            }
            System.err.println("Deder server not running, starting it...");
            log("Deder server not running, starting it...");
            return launchServer(isBspClient, serverProps, maxConnectDuration);
        }
    }

    /** Starts the server process and waits until it accepts connections, or `maxConnectDuration` passes. The caller
     * holds the start lock. Returns when the process was started. */
    private Instant launchServer(boolean isBspClient, Properties serverProps, java.time.Duration maxConnectDuration)
            throws Exception {
        ensureJavaInstalled();

        // Use ArtifactManager for version resolution and artifact handling
        var artifactManager = new ArtifactManager(this::log);
        var serverVersion = artifactManager.resolveServerVersion(serverProps);
        artifactManager.ensureArtifactsAvailable(serverVersion, serverProps);

        startServerProcess(isBspClient, serverProps);
        System.err.println("Deder server started.");
        log("Deder server started.");
        var startedAt = Instant.now();
        while (!ServerVersionCheck.canConnect(ServerVersionCheck.CLI_SOCKET)
                && Instant.now().isBefore(startedAt.plus(maxConnectDuration))) {
            Thread.sleep(100);
        }
        return startedAt;
    }

    private void ensureJavaInstalled() throws Exception {
        log("Checking if Java is installed...");
        var processBuilder = new ProcessBuilder("java", "-version");
        processBuilder.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
        processBuilder.redirectErrorStream(true);
        var process = processBuilder.start();
        int exitCode = process.waitFor();
        if (exitCode != 0) {
            var msg = "Java is not installed or not in PATH. Please install Java to run Deder.";
            System.err.println(msg);
            log(msg);
            System.exit(1);
        }
        log("Java looks ok.");
    }

    private void startServerProcess(boolean isBspClient, Properties serverProps) throws Exception {
        var cwd = Paths.get(".").toAbsolutePath();
        var serverLogFile = Path.of(".deder/logs/server.log");
        Files.writeString(serverLogFile, "=".repeat(50) + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.APPEND, StandardOpenOption.CREATE);
        var javaOpts = serverProps.getProperty("JAVA_OPTS", "");
        var processArgs = new ArrayList<String>();
        // detach server process so it keeps running after client exits
        var osname = System.getProperty("os.name").toLowerCase();
        if (osname.contains("win")) {
            processArgs.add("cmd");
            processArgs.add("/c");
            processArgs.add("start");
            processArgs.add("/B");
        } else if (osname.contains("mac")) {
            processArgs.add("nohup");
        } else {
            processArgs.add("setsid");
        }
        processArgs.add("java");
        if (!javaOpts.isBlank()) {
            processArgs.addAll(Arrays.asList(javaOpts.split(" ")));
        }
        processArgs.add("-cp");
        processArgs.add(".deder/server.jar");
        processArgs.add("ba.sake.deder.ServerMain");
        processArgs.add("--root-dir");
        processArgs.add(cwd.toString());
        var processBuilder = new ProcessBuilder(processArgs);
        processBuilder.redirectOutput(ProcessBuilder.Redirect.appendTo(serverLogFile.toFile()));
        processBuilder.redirectErrorStream(true);
        var serverProcess = processBuilder.start();
        var exited = serverProcess.waitFor(2, TimeUnit.SECONDS);
        if (exited && serverProcess.exitValue() != 0) {
            System.err.println("Failed to start Deder server. Please check logs for details: ");
            System.err.println(logFile.toAbsolutePath());
            System.err.println(serverLogFile.toAbsolutePath());
            if (isBspClient) {
                System.err.println("Maybe BSP is disabled? Check .deder/server.properties");
            }
            System.exit(1);
        }
    }

    private void writeBspInstallScript(ProcessHandle processHandle, Properties serverProps) throws IOException {
        System.err.println("Installing BSP config...");
        var clientCommand = resolveClientCommand(processHandle);
        var argv = new ArrayList<>(clientCommand);
        argv.add("bsp");
        Files.createDirectories(Path.of(".bsp"));

        var artifactManager = new ArtifactManager(this::log);
        var serverVersion = artifactManager.resolveServerVersion(serverProps);
        var serverLocalPath = serverProps.getProperty("localPath");
        if (serverLocalPath != null && !serverLocalPath.isBlank()) {
            serverVersion = "local";
        }
        var bspConfig = new BspConfig("deder-bsp", argv, serverVersion, "2.2.0-M2", List.of("java", "scala"));
        var bspConfigJson = io.avaje.jsonb.Jsonb.builder().build().type(BspConfig.class).toJsonPretty(bspConfig);
        var bspConfigPath = Path.of(".bsp/deder-bsp.json");
        Files.writeString(bspConfigPath, bspConfigJson + System.lineSeparator(), StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING);
        System.err.println("BSP config installed at " + bspConfigPath + " (client: " + String.join(" ", clientCommand) + ")");
    }

    /** Command that starts this client: `deder` from PATH (stable across brew/package-manager upgrades) if present,
     * otherwise this executable, or `java -jar <this jar>` when running from a JAR. */
    private List<String> resolveClientCommand(ProcessHandle processHandle) {
        var runningJar = runningJarPath();
        var onPath = lookupDederOnPath();
        if (onPath.isPresent()) {
            runningJar.filter(jar -> !isSameFile(jar, Path.of(onPath.get()))).ifPresent(jar -> System.err.println(
                    "Note: using 'deder' from PATH (" + onPath.get() + "), not the client JAR you ran (" + jar + ")."));
            return List.of(onPath.get());
        }
        var executable = processHandle.info().command().orElseThrow(
                () -> new IllegalStateException("Cannot determine client executable path"));
        if (runningJar.isPresent()) {
            // `executable` is the java binary here
            return List.of(executable, "-jar", runningJar.get().toString());
        }
        return List.of(executable);
    }

    private Optional<String> lookupDederOnPath() {
        try {
            var osname = System.getProperty("os.name").toLowerCase();
            var lookupCmd = osname.contains("win") ? "where" : "which";
            var proc = new ProcessBuilder(lookupCmd, "deder").start();
            var result = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            proc.waitFor();
            // `where` lists all matches, one per line
            return result.lines().map(String::strip).filter(l -> !l.isEmpty()).findFirst();
        } catch (Exception ignored) {
            return Optional.empty();
        }
    }

    /** Path of the JAR this client runs from, empty for a native executable. */
    private static Optional<Path> runningJarPath() {
        try {
            var codeSource = Main.class.getProtectionDomain().getCodeSource();
            if (codeSource == null || codeSource.getLocation() == null) return Optional.empty();
            var path = Path.of(codeSource.getLocation().toURI()).toAbsolutePath();
            return Files.isRegularFile(path) ? Optional.of(path) : Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private static boolean isSameFile(Path a, Path b) {
        try {
            return Files.isSameFile(a, b);
        } catch (IOException e) {
            return false;
        }
    }

    private void log(String message) {
        try {
            var logMessage = "[" + LocalDateTime.now().truncatedTo(ChronoUnit.MILLIS) + "] " + message;
            Files.writeString(logFile, logMessage + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}