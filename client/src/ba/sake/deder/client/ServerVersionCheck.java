package ba.sake.deder.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import ba.sake.deder.client.cli.ClientMessage;
import io.avaje.jsonb.Jsonb;

/**
 * Stops a running server whose version is not the configured one (e.g. after a change of `amends` in deder.pkl), so
 * that the client starts the right one. A server that is in use is left alone, with a warning.
 */
final class ServerVersionCheck {

    static final Path CLI_SOCKET = Path.of(".deder/server-cli.sock");
    private static final Path TOOLING_SOCKET = Path.of(".deder/server-tooling.sock");
    private static final Path SERVER_LOCK = Path.of(".deder/server.lock");
    static final Path CLIENT_LOGS = Path.of(".deder/logs/client");

    /** Last line in the log of a client that waits for the start lock: it is not using the server. */
    private static final String WAITING = "Waiting for the server start lock";

    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration REQUESTS_TIMEOUT = Duration.ofSeconds(5);

    private final Consumer<String> logger;
    private final Properties serverProps;
    private final ArtifactManager artifacts;

    ServerVersionCheck(Consumer<String> logger, Properties serverProps) {
        this.logger = logger;
        this.serverProps = serverProps;
        this.artifacts = new ArtifactManager(logger);
    }

    record Mismatch(String running, String configured) {}

    /** Only reads local files. Empty also when either version is unknown, or with a localPath server. */
    Optional<Mismatch> mismatch() {
        var configured = artifacts.configuredVersion(serverProps);
        var running = artifacts.currentVersion();
        if (configured.isEmpty() || running.isEmpty() || configured.get().equals(running.get())) {
            return Optional.empty();
        }
        return Optional.of(new Mismatch(running.get(), configured.get()));
    }

    /**
     * Stops the running server if its version is not the configured one and nobody uses it. `startNew` is called after
     * that, still under the start lock, so that concurrent clients can't stop the new server or start another one.
     */
    void restartIfChanged(StartServer startNew) throws Exception {
        if (mismatch().isEmpty() || !canConnect(CLI_SOCKET)) return;
        try (var lock = StartLock.acquire(logger)) {
            // another client may have restarted it while this one waited
            var mismatch = mismatch();
            if (mismatch.isEmpty() || !canConnect(CLI_SOCKET)) return;
            var running = mismatch.get().running();
            var configured = mismatch.get().configured();
            var change = "Server version changed (" + running + " -> " + configured + ")";

            var usage = serverUsage();
            if (usage.isPresent()) {
                warn(change + ", but " + usage.get() + ". Still using " + running
                        + ", run 'deder shutdown' to switch.");
                return;
            }
            try {
                artifacts.prefetch(configured, serverProps);
            } catch (Exception e) {
                warn(change + ", but " + configured + " could not be downloaded: " + e.getMessage()
                        + ". Still using " + running + ".");
                return;
            }
            warn(change + ", restarting the server...");
            stopServer();
            startNew.start();
        }
    }

    interface StartServer {
        void start() throws Exception;
    }

    private void warn(String message) {
        logger.accept(message);
        System.err.println(message);
    }

    /** Why the server can't be stopped now, empty if it is idle. */
    private Optional<String> serverUsage() {
        // an idle --watch has no request in flight, so look for the clients themselves
        var cliClient = liveClient("cli-client_").or(() -> liveClient("api-client_"));
        if (cliClient.isPresent()) {
            return Optional.of("another deder command is using the server (PID " + cliClient.get() + ")");
        }
        try {
            return hasRequestsInFlight() ? Optional.of("the server is busy") : Optional.empty();
        } catch (Exception e) {
            // servers before v0.25.0 can't tell; without an IDE nobody else can be using it
            logger.accept("Could not list the requests in flight: " + e);
            return liveClient("bsp-client_").map(pid -> "an IDE may be using the server (PID " + pid + ")");
        }
    }

    /** PID of another running client. Every client has a log file named `<type>_<timestamp>_<pid>.log`. */
    private Optional<Long> liveClient(String logPrefix) {
        try (var logs = Files.newDirectoryStream(CLIENT_LOGS, logPrefix + "*.log")) {
            for (var log : logs) {
                var name = log.getFileName().toString();
                var pid = Long.parseLong(name.substring(name.lastIndexOf('_') + 1, name.length() - ".log".length()));
                if (pid != ProcessHandle.current().pid() && wroteLog(pid, log) && !isWaiting(log)) {
                    return Optional.of(pid);
                }
            }
        } catch (IOException | NumberFormatException e) {
            logger.accept("Could not check for running clients: " + e);
        }
        return Optional.empty();
    }

    /** False if the client is gone, also when a newer process got its PID. */
    private static boolean wroteLog(long pid, Path log) throws IOException {
        var process = ProcessHandle.of(pid).filter(ProcessHandle::isAlive);
        if (process.isEmpty()) return false;
        var lastWrite = Files.getLastModifiedTime(log).toInstant();
        // start times are not exact on every OS
        return process.get().info().startInstant().map(s -> !s.minusSeconds(2).isAfter(lastWrite)).orElse(true);
    }

    private static boolean isWaiting(Path log) throws IOException {
        return Files.readString(log, StandardCharsets.UTF_8).stripTrailing().endsWith(WAITING);
    }

    private static boolean hasRequestsInFlight() throws Exception {
        try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.connect(UnixDomainSocketAddress.of(TOOLING_SOCKET));
            var response = new CompletableFuture<String>();
            Thread.ofVirtual().start(() -> {
                try {
                    var request = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"requests/list\"}\n";
                    Channels.newOutputStream(channel).write(request.getBytes(StandardCharsets.UTF_8));
                    var in = new InputStreamReader(Channels.newInputStream(channel), StandardCharsets.UTF_8);
                    response.complete(new BufferedReader(in).readLine());
                } catch (Exception e) {
                    response.completeExceptionally(e);
                }
            });
            var line = response.get(REQUESTS_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            if (line != null && Jsonb.builder().build().type(Object.class).fromJson(line) instanceof Map<?, ?> json
                    && json.get("result") instanceof List<?> requests) {
                return !requests.isEmpty();
            }
            throw new IOException("Unexpected response: " + line);
        }
    }

    private void stopServer() throws Exception {
        try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.connect(UnixDomainSocketAddress.of(CLI_SOCKET));
            var json = Jsonb.builder().build().type(ClientMessage.class).toJson(new ClientMessage.Shutdown(Map.of()));
            Channels.newOutputStream(channel).write((json + "\n").getBytes(StandardCharsets.UTF_8));
            // keep the connection open meanwhile, the server still writes its answer to it
            awaitServerExit();
        }
    }

    /** The server holds its lock until its process exits. */
    private static void awaitServerExit() throws Exception {
        var deadline = Instant.now().plus(STOP_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            try (var file = new RandomAccessFile(SERVER_LOCK.toFile(), "rw"); var lock = file.getChannel().tryLock()) {
                if (lock != null) return;
            }
            Thread.sleep(50);
        }
        throw new IOException("The old Deder server did not stop in " + STOP_TIMEOUT.toSeconds()
                + " seconds, run 'deder shutdown' and try again.");
    }

    static boolean canConnect(Path socket) {
        try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            return channel.connect(UnixDomainSocketAddress.of(socket));
        } catch (IOException e) {
            return false;
        }
    }

    /** Held while a client stops or starts the server of this project. The OS releases it if the client dies. */
    static final class StartLock implements AutoCloseable {
        private final RandomAccessFile file;
        /** Whether another client held the lock, so it probably started the server. */
        final boolean waited;

        private StartLock(RandomAccessFile file, boolean waited) {
            this.file = file;
            this.waited = waited;
        }

        static StartLock acquire(Consumer<String> logger) throws IOException {
            logger.accept(WAITING);
            var file = new RandomAccessFile(".deder/server-start.lock", "rw");
            try {
                var waited = file.getChannel().tryLock() == null;
                if (waited) file.getChannel().lock();
                logger.accept("Got the server start lock");
                return new StartLock(file, waited);
            } catch (IOException | RuntimeException e) {
                file.close();
                throw e;
            }
        }

        @Override
        public void close() throws IOException {
            file.close();
        }
    }
}
