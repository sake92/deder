package ba.sake.deder.client;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/*
 * Client-side part of `deder doctor`.
 * These checks never need a running server, so they still help when the server cannot start
 * (no/old java, broken server.properties, a hung server holding the lock..).
 * Project config, plugins etc are checked by the server afterwards.
 */
public class Doctor {

    public enum Status {
        OK, INFO, WARN, FAIL
    }

    public record Check(Status status, String name, String message, String hint) {
    }

    /** Server lock/socket state, decides whether we may talk to (or start) the server. */
    public enum ServerState {
        NOT_RUNNING, RUNNING, UNRESPONSIVE
    }

    static final int MIN_JAVA_VERSION = 21;

    // keys read by the client or the server, see docs/content/reference/server-properties.md
    static final Set<String> KNOWN_PROPERTIES = Set.of(
            "version", "localPath", "testRunnerLocalPath", "JAVA_OPTS", "maxConnectSeconds",
            "logLevel", "maxInactiveSeconds", "taskLockTimeoutSeconds", "cancelGracePeriodMs",
            "forkTestFlushIntervalMs", "compileProgressIntervalMs", "watchDebounceMillis",
            "logRolloverPattern", "logMaxHistory", "logTotalSizeCap",
            "toolingOutputRequests", "toolingOutputMaxEntries", "pklHttpRewrites");

    // mirrors ServerProperties.scala requirements
    private static final Map<String, Long> INT_PROPERTIES_MIN = Map.of(
            "maxConnectSeconds", 1L,
            "maxInactiveSeconds", Long.MIN_VALUE,
            "taskLockTimeoutSeconds", 1L,
            "watchDebounceMillis", Long.MIN_VALUE,
            "logMaxHistory", 0L,
            "toolingOutputRequests", 0L,
            "toolingOutputMaxEntries", 1L);
    private static final Map<String, Long> LONG_PROPERTIES_MIN = Map.of(
            "cancelGracePeriodMs", 0L,
            "forkTestFlushIntervalMs", Long.MIN_VALUE,
            "compileProgressIntervalMs", 0L);

    // logback Level.toLevel silently falls back to DEBUG for anything else
    private static final Set<String> LOG_LEVELS = Set.of("OFF", "ERROR", "WARN", "INFO", "DEBUG", "TRACE", "ALL");
    // logback FileSize.valueOf
    private static final Pattern FILE_SIZE_PATTERN = Pattern.compile("([0-9]+)\\s*(|kb|mb|gb)s?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern JAVA_VERSION_PATTERN = Pattern.compile("version \"([^\"]+)\"");

    private final Consumer<String> logger;
    private final Properties serverProps;
    private final List<Check> checks = new ArrayList<>();
    private ServerState serverState = ServerState.NOT_RUNNING;

    public Doctor(Consumer<String> logger, Properties serverProps) {
        this.logger = logger;
        this.serverProps = serverProps;
    }

    public List<Check> runChecks(String clientVersion) {
        add(Status.INFO, "Client", clientVersion + " (" + System.getProperty("os.name") + " "
                + System.getProperty("os.arch") + ")", null);
        checkJava();
        checkCache();
        checkProject();
        checkServerProperties();
        checkServerProcess();
        checkBsp();
        return checks;
    }

    public ServerState serverState() {
        return serverState;
    }

    public boolean hasFailures() {
        return checks.stream().anyMatch(c -> c.status() == Status.FAIL);
    }

    public static String render(List<Check> checks) {
        var sb = new StringBuilder();
        for (var c : checks) {
            sb.append(renderStatus(c.status())).append(' ').append(c.name()).append(": ").append(c.message());
            if (c.hint() != null) {
                sb.append(System.lineSeparator()).append("       -> ").append(c.hint());
            }
            sb.append(System.lineSeparator());
        }
        return sb.toString();
    }

    private static String renderStatus(Status status) {
        return switch (status) {
            case OK -> "[ OK ]";
            case INFO -> "[INFO]";
            case WARN -> "[WARN]";
            case FAIL -> "[FAIL]";
        };
    }

    private void add(Status status, String name, String message, String hint) {
        checks.add(new Check(status, name, message, hint));
        logger.accept("doctor " + status + " " + name + ": " + message);
    }

    private void checkCache() {
        var cacheDir = ArtifactCache.defaultCacheDir();
        var legacy = ArtifactCache.legacyCacheDir();
        if (Files.isDirectory(legacy) && !legacy.equals(cacheDir)) {
            add(Status.INFO, "Cache", cacheDir.toString(),
                    "The old cache at " + legacy + " is no longer used, you can delete it");
        } else {
            add(Status.INFO, "Cache", cacheDir.toString(), null);
        }
    }

    /* the server is launched with the `java` from PATH, so that's the one that matters */
    private void checkJava() {
        String output;
        try {
            var process = new ProcessBuilder("java", "-version").redirectErrorStream(true).start();
            output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
                add(Status.FAIL, "Java", "`java -version` failed: " + output.strip(), "Install JDK "
                        + MIN_JAVA_VERSION + "+ and put it on PATH");
                return;
            }
        } catch (Exception e) {
            add(Status.FAIL, "Java", "`java` not found on PATH (" + e.getMessage() + ")",
                    "Install JDK " + MIN_JAVA_VERSION + "+ and put it on PATH");
            return;
        }
        var matcher = JAVA_VERSION_PATTERN.matcher(output);
        if (!matcher.find()) {
            add(Status.WARN, "Java", "Could not parse `java -version` output: " + output.strip(), null);
            return;
        }
        var version = matcher.group(1);
        var major = parseJavaMajor(version);
        var firstLine = output.lines().findFirst().orElse(version).strip();
        if (major < 0) {
            add(Status.WARN, "Java", "Could not parse Java version: " + firstLine, null);
        } else if (major < MIN_JAVA_VERSION) {
            add(Status.FAIL, "Java", firstLine, "Deder server requires JDK " + MIN_JAVA_VERSION
                    + "+, make sure a newer `java` comes first on PATH");
        } else {
            add(Status.OK, "Java", firstLine, null);
        }
    }

    static int parseJavaMajor(String version) {
        try {
            // "1.8.0_392" -> 8, "21.0.2" -> 21, "25-ea" -> 25
            var v = version.startsWith("1.") ? version.substring(2) : version;
            var end = 0;
            while (end < v.length() && Character.isDigit(v.charAt(end))) end++;
            return Integer.parseInt(v.substring(0, end));
        } catch (Exception e) {
            return -1;
        }
    }

    private void checkProject() {
        var dederPkl = Path.of("deder.pkl");
        if (!Files.isRegularFile(dederPkl)) {
            add(Status.FAIL, "Project", "No deder.pkl in " + Path.of("").toAbsolutePath(),
                    "Run deder from the project root, or create a project with `deder import`");
            return;
        }
        var pklVersion = new ArtifactManager(logger).parseProjectVersion();
        var explicitVersion = serverProps.getProperty("version", "").strip();
        var localPath = serverProps.getProperty("localPath", "").strip();
        String serverVersion;
        if (!localPath.isEmpty()) serverVersion = "local build (localPath)";
        else if (!explicitVersion.isEmpty()) serverVersion = explicitVersion + " (server.properties)";
        else serverVersion = pklVersion.map(v -> v + " (PklProject)").orElse("latest release");
        add(Status.OK, "Project", "deder.pkl found, server version: " + serverVersion, null);
    }

    private void checkServerProperties() {
        var name = "server.properties";
        var propFile = Path.of(".deder/server.properties");
        if (!Files.exists(propFile)) {
            add(Status.OK, name, "not present, using defaults", null);
            return;
        }
        var problems = 0;
        for (var key : new TreeSet<>(serverProps.stringPropertyNames())) {
            var value = serverProps.getProperty(key).strip();
            if (!KNOWN_PROPERTIES.contains(key)) {
                var suggestion = closestKnownProperty(key);
                add(Status.WARN, name, "Unknown property '" + key + "', it is ignored",
                        suggestion.map(k -> "Did you mean '" + k + "'?").orElse(null));
                problems++;
                continue;
            }
            var error = validateProperty(key, value);
            if (error != null) {
                add(error.status(), name, key + "=" + value + ": " + error.message(), error.hint());
                problems++;
            }
        }
        if (problems == 0) {
            add(Status.OK, name, "valid", null);
        }
    }

    static Optional<String> closestKnownProperty(String key) {
        var lower = key.toLowerCase(Locale.ROOT);
        return KNOWN_PROPERTIES.stream()
                .filter(k -> editDistance(lower, k.toLowerCase(Locale.ROOT)) <= 2)
                .min(Comparator.comparingInt(k -> editDistance(lower, k.toLowerCase(Locale.ROOT))));
    }

    private static int editDistance(String a, String b) {
        var prev = new int[b.length() + 1];
        var curr = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            curr[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                var cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            var tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[b.length()];
    }

    // FAIL means the server won't start/work, WARN that it silently does something else than intended
    private record PropertyError(Status status, String message, String hint) {
        PropertyError(String message, String hint) {
            this(Status.FAIL, message, hint);
        }
    }

    private PropertyError validateProperty(String key, String value) {
        if (INT_PROPERTIES_MIN.containsKey(key) || LONG_PROPERTIES_MIN.containsKey(key)) {
            var isInt = INT_PROPERTIES_MIN.containsKey(key);
            var min = isInt ? INT_PROPERTIES_MIN.get(key) : LONG_PROPERTIES_MIN.get(key);
            long parsed;
            try {
                parsed = isInt ? Integer.parseInt(value) : Long.parseLong(value);
            } catch (NumberFormatException e) {
                return new PropertyError("not a valid " + (isInt ? "integer" : "number"),
                        "The server fails to start with an invalid value");
            }
            if (parsed < min) {
                return new PropertyError("must be >= " + min, "The server fails to start with this value");
            }
            return null;
        }
        return switch (key) {
            case "logLevel" -> {
                if (value.equalsIgnoreCase("WARNING")) {
                    yield new PropertyError(Status.WARN, "not a log level, logging falls back to DEBUG", "Use WARN");
                }
                yield LOG_LEVELS.contains(value.toUpperCase(Locale.ROOT)) ? null
                        : new PropertyError(Status.WARN, "unknown log level, logging falls back to DEBUG",
                                "Use one of " + String.join(", ", new TreeSet<>(LOG_LEVELS)));
            }
            case "logTotalSizeCap" -> FILE_SIZE_PATTERN.matcher(value).matches() ? null
                    : new PropertyError("invalid size", "Use a number with an optional KB/MB/GB suffix, e.g. 500MB");
            case "localPath", "testRunnerLocalPath" -> value.isEmpty() || Files.isRegularFile(Path.of(value)) ? null
                    : new PropertyError("file does not exist", "Build it first, or remove the property");
            default -> null;
        };
    }

    private void checkServerProcess() {
        var name = "Server";
        var lock = Path.of(".deder/server.lock");
        var socket = Path.of(".deder/server-cli.sock");
        Optional<ProcessHandle> process = Optional.empty();
        long pid = -1;
        if (Files.isRegularFile(lock)) {
            try {
                var content = Files.readString(lock).strip();
                if (!content.isEmpty()) {
                    pid = Long.parseLong(content);
                    process = ProcessHandle.of(pid).filter(ProcessHandle::isAlive);
                }
            } catch (IOException | NumberFormatException e) {
                logger.accept("Could not read server lock: " + e.getMessage());
            }
        }
        var socketResponds = Files.exists(socket) && canConnect(socket);
        if (socketResponds) {
            serverState = ServerState.RUNNING;
            add(Status.OK, name, "running" + (process.isPresent() ? " (PID " + pid + ")" : ""), null);
            new ServerVersionCheck(logger, serverProps).mismatch().ifPresent(m -> add(Status.WARN, name,
                    "running version " + m.running() + ", but " + m.configured() + " is configured",
                    "The next command restarts it if it is not in use, or run `deder shutdown`"));
        } else if (process.isPresent() && isDederServer(process.get())) {
            serverState = ServerState.UNRESPONSIVE;
            add(Status.FAIL, name, "process " + pid + " holds the server lock but does not accept connections",
                    "Run `deder shutdown` to stop it, check .deder/logs/server.log for details");
        } else {
            serverState = ServerState.NOT_RUNNING;
            var stale = Files.exists(socket) ? " (stale socket file is cleaned up on next start)" : "";
            add(Status.INFO, name, "not running, it will be started for the server-side checks" + stale, null);
        }
    }

    private boolean canConnect(Path socket) {
        try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.connect(UnixDomainSocketAddress.of(socket));
            return true;
        } catch (IOException e) {
            logger.accept("Could not connect to " + socket + ": " + e.getMessage());
            return false;
        }
    }

    private static boolean isDederServer(ProcessHandle process) {
        // PIDs can be reused, so only blame a process that looks like a deder server
        var args = process.info().arguments().orElse(null);
        if (args == null) return true; // can't tell (e.g. restricted), assume it is
        return Arrays.asList(args).contains("ba.sake.deder.ServerMain");
    }

    private void checkBsp() {
        var name = "BSP";
        var bspDir = Path.of(".bsp");
        var dederBsp = bspDir.resolve("deder-bsp.json");
        if (!Files.isRegularFile(dederBsp)) {
            add(Status.INFO, name, ".bsp/deder-bsp.json not found",
                    "Run `deder bsp install` if you use IntelliJ (Metals detects Deder automatically)");
        } else {
            try {
                var json = Files.readString(dederBsp);
                var argvMatcher = Pattern.compile("\"argv\"\\s*:\\s*\\[\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
                if (!argvMatcher.find()) {
                    add(Status.FAIL, name, ".bsp/deder-bsp.json has no argv", "Run `deder bsp install`");
                } else {
                    var clientPath = argvMatcher.group(1).replace("\\\\", "\\");
                    var clientFile = Path.of(clientPath);
                    if (!Files.isRegularFile(clientFile) || !Files.isExecutable(clientFile)) {
                        add(Status.FAIL, name, "BSP client '" + clientPath + "' is not an executable file",
                                "Run `deder bsp install` to point it at the current client");
                    } else {
                        add(Status.OK, name, ".bsp/deder-bsp.json uses " + clientPath, null);
                    }
                }
            } catch (IOException e) {
                add(Status.FAIL, name, "Cannot read .bsp/deder-bsp.json: " + e.getMessage(), null);
            }
        }
        // other build servers' configs make IDEs ask which one to use, or silently pick the wrong one
        if (Files.isDirectory(bspDir)) {
            try (var files = Files.list(bspDir)) {
                var others = files.map(p -> p.getFileName().toString())
                        .filter(f -> f.endsWith(".json") && !f.equals("deder-bsp.json"))
                        .sorted().toList();
                if (!others.isEmpty()) {
                    add(Status.WARN, name, "Other BSP configs found in .bsp/: " + String.join(", ", others),
                            "IDEs may connect to another build server, delete them if you only use Deder");
                }
            } catch (IOException e) {
                logger.accept("Could not list .bsp: " + e.getMessage());
            }
        }
    }
}
