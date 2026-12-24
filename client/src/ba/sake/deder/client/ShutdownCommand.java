package ba.sake.deder.client;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** `deder shutdown` options, and `deder shutdown --all`, which works from any directory and needs no project. */
final class ShutdownCommand {

    private ShutdownCommand() {}

    private static final String HELP = """
            Shut down the Deder server of this project.

            Options:
              --all        Shut down all your Deder servers, of every project, including busy ones
              --dry-run    With --all: only list the servers, don't stop them""";

    private static final String SERVER_MAIN_CLASS = "ba.sake.deder.ServerMain";

    /** Limits --all to servers under this directory, so that tests can't stop the developer's own servers. */
    private static final String ROOTS_UNDER_PROPERTY = "deder.internal.shutdownAllUnder";

    private static final Duration TERMINATE_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration KILL_TIMEOUT = Duration.ofSeconds(5);

    record Server(ProcessHandle process, Path root) {}

    /** Returns the exit code, or null when this is a plain `deder shutdown` of the current project's server. */
    static Integer handleLocally(List<String> args) {
        if (args.contains("--help") || args.contains("-h")) {
            System.out.println(HELP);
            return 0;
        }
        var all = false;
        var dryRun = false;
        for (var arg : args) {
            switch (arg) {
                case "--all" -> all = true;
                case "--dry-run" -> dryRun = true;
                case "--no-color" -> { } // accepted by every command, the output has no colors
                default -> {
                    System.err.println("Unknown argument: " + arg + "\n\n" + HELP);
                    return 1;
                }
            }
        }
        if (all) return shutdownAll(dryRun);
        if (dryRun) {
            System.err.println("--dry-run only works together with --all");
            return 1;
        }
        return null;
    }

    /** The project root of a Deder server process, empty if the process isn't one (or its arguments are hidden). */
    static Optional<Path> serverRoot(ProcessHandle process) {
        var args = Arrays.asList(process.info().arguments().orElse(new String[0]));
        // exact arguments, a substring could match e.g. a shell script that mentions the class
        var i = args.indexOf(SERVER_MAIN_CLASS);
        if (i < 0 || i + 2 >= args.size() || !args.get(i + 1).equals("--root-dir")) return Optional.empty();
        try {
            return Optional.of(Path.of(args.get(i + 2))).filter(Path::isAbsolute).map(Path::normalize);
        } catch (InvalidPathException e) {
            return Optional.empty();
        }
    }

    private static int shutdownAll(boolean dryRun) {
        if (System.getProperty("os.name", "").startsWith("Windows")) {
            System.err.println("'deder shutdown --all' is not supported on Windows, "
                    + "run 'deder shutdown' in each project instead.");
            return 1;
        }
        var servers = findServers();
        if (servers.isEmpty()) {
            System.out.println("No running Deder servers found.");
            return 0;
        }
        if (dryRun) {
            servers.forEach(s -> print("Would stop", s));
            return 0;
        }

        // By PID, not over the socket: several servers can run in the same project (e.g. if its lock file was deleted),
        // and only one of them owns the socket.
        servers.forEach(s -> s.process().destroy());
        awaitExit(servers, TERMINATE_TIMEOUT);
        servers.stream().map(Server::process).filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
        awaitExit(servers, KILL_TIMEOUT);

        var exitCode = 0;
        for (var server : servers) {
            if (server.process().isAlive()) {
                print("Failed to stop", server);
                exitCode = 1;
            } else {
                print("Stopped", server);
            }
        }
        return exitCode;
    }

    private static List<Server> findServers() {
        var user = ProcessHandle.current().info().user();
        var under = Optional.ofNullable(System.getProperty(ROOTS_UNDER_PROPERTY)).map(Path::of);
        return ProcessHandle.allProcesses()
                .filter(p -> p.info().user().equals(user))
                .flatMap(p -> serverRoot(p).map(root -> new Server(p, root)).stream())
                .filter(s -> under.isEmpty() || s.root().startsWith(under.get()))
                .sorted(Comparator.comparing(Server::root))
                .toList();
    }

    /** Waits until all servers exit, at most `timeout` in total. */
    private static void awaitExit(List<Server> servers, Duration timeout) {
        var deadline = System.nanoTime() + timeout.toNanos();
        for (var server : servers) {
            try {
                server.process().onExit().get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (TimeoutException | ExecutionException e) {
                // still alive, the caller checks
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static void print(String status, Server server) {
        System.out.println(status + " PID " + server.process().pid() + "  " + server.root());
    }
}
