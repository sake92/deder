package ba.sake.deder.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

import ba.sake.deder.client.cli.DederCliClient;

/**
 * `deder new`: creates a project from a built-in template. Runs in the client, without a server.
 * Templates are plain files in resources (ba/sake/deder/client/templates/), with {{placeholders}} replaced as text.
 */
public class NewProject {

    record Template(String name, String description, List<String> files) {}

    // keep in sync with the server's TabCompleter
    static final List<Template> TEMPLATES = List.of(
            new Template("hello", "Scala 3 app with a test",
                    List.of("deder.pkl", "README.md", "app/src/Main.scala", "app/test/src/MainSuite.scala")),
            new Template("scalajs", "Scala.js app with a test, runs on Node.js",
                    List.of("deder.pkl", "README.md", "app/src/Main.scala", "app/test/src/MainSuite.scala")),
            new Template("scalanative", "Scala Native app with a test, builds a native executable",
                    List.of("deder.pkl", "README.md", "app/src/Main.scala", "app/test/src/MainSuite.scala")),
            new Template("cross", "Library cross-built for Scala 2.13 and 3, on JVM, Scala.js and Scala Native",
                    List.of("deder.pkl", "README.md", "core/src/Greeting.scala", "core/test/src/GreetingSuite.scala")),
            new Template("plugin", "Deder plugin that adds a task",
                    List.of("deder.pkl", "README.md", "src/{{className}}Impl.scala", "resources/{{className}}.pkl",
                            "resources/META-INF/services/ba.sake.deder.plugin.DederPlugin")));

    static final String DEFAULT_TEMPLATE = "hello";

    private static final String RESOURCE_DIR = "/ba/sake/deder/client/templates/";

    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_-]*");
    private static final Pattern PACKAGE = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");
    /** A published version: a release, or a release candidate like 1.0.0-rc.1. */
    private static final Pattern RELEASE = Pattern.compile("\\d+\\.\\d+\\.\\d+(-rc\\.\\d+)?");
    private static final Set<String> KEYWORDS = Set.of(
            "abstract", "case", "catch", "class", "def", "do", "else", "enum", "export", "extends", "false", "final",
            "finally", "for", "given", "if", "implicit", "import", "lazy", "match", "new", "null", "object",
            "override", "package", "private", "protected", "return", "sealed", "super", "then", "throw", "trait",
            "true", "try", "type", "val", "var", "while", "with", "yield", "int", "long", "boolean", "char", "byte",
            "short", "float", "double", "void", "static", "public", "interface", "native", "transient", "volatile",
            "switch", "default", "goto", "const", "assert", "instanceof", "strictfp", "synchronized", "throws");

    static final String HELP = """
            Create a new project from a template.

            Usage: deder new <name> [--template <template>] [--package <package>]

            Creates the directory <name> with a deder.pkl and some code to start from.

            Options:
              -t, --template <template>  Template to use, default: hello
              -p, --package <package>    Package of the generated code, default: <name> in lowercase,
                                         without '-' and '_'
              -l, --list                 List the templates

            Templates:
            %s""".formatted(templateList());

    /** Returns the exit code. */
    public static int run(List<String> args) {
        String name = null;
        String template = DEFAULT_TEMPLATE;
        String pkg = null;
        for (int i = 0; i < args.size(); i++) {
            var arg = args.get(i);
            switch (arg) {
                case "-h", "--help" -> {
                    System.out.println(HELP);
                    return 0;
                }
                case "-l", "--list" -> {
                    System.out.println(templateList());
                    return 0;
                }
                case "-t", "--template", "-p", "--package" -> {
                    if (i + 1 >= args.size()) {
                        return fail("Missing value for " + arg + ".");
                    }
                    var value = args.get(++i);
                    if (arg.equals("-t") || arg.equals("--template")) template = value;
                    else pkg = value;
                }
                default -> {
                    if (arg.startsWith("-")) {
                        return fail("Unknown option '" + arg + "'.");
                    }
                    if (name != null) {
                        return fail("Expected one project name, got '" + name + "' and '" + arg + "'.");
                    }
                    name = arg;
                }
            }
        }
        if (name == null) {
            return fail("Missing the project name, e.g. 'deder new my-app'.");
        }
        if (!NAME.matcher(name).matches()) {
            return fail("Invalid project name '" + name
                    + "': use letters, digits, '-' and '_', starting with a letter.");
        }
        var selected = findTemplate(template);
        if (selected == null) {
            return fail("Unknown template '" + template + "'. Templates:\n" + templateList());
        }
        if (pkg == null) {
            pkg = name.toLowerCase().replaceAll("[-_]", "");
        }
        if (!PACKAGE.matcher(pkg).matches()) {
            return fail("Invalid package '" + pkg + "': use lowercase identifiers separated by '.', e.g. com.example.app.");
        }
        for (var part : pkg.split("\\.")) {
            if (KEYWORDS.contains(part)) {
                return fail("Package '" + pkg + "' contains the keyword '" + part + "'. Choose another one with --package.");
            }
        }

        var targetDir = Path.of(name).toAbsolutePath();
        try {
            if (Files.exists(targetDir) && !(Files.isDirectory(targetDir) && isEmpty(targetDir))) {
                return fail(targetDir + " already exists and is not an empty directory.");
            }
            var values = placeholderValues(name, pkg);
            for (var file : selected.files()) {
                var content = render(readResource(selected.name() + "/" + file), values);
                var target = targetDir.resolve(render(file, values));
                Files.createDirectories(target.getParent());
                Files.writeString(target, content);
            }
            Files.writeString(targetDir.resolve(".gitignore"), readResource("gitignore"));
        } catch (IOException e) {
            return fail("Could not create the project: " + e.getMessage());
        }
        System.out.println("Created " + name + " from the " + selected.name() + " template. Next:");
        System.out.println();
        System.out.println("  cd " + name);
        System.out.println(selected.name().equals("plugin") ? "  deder exec -t compile" : "  deder exec -t test");
        System.out.println();
        System.out.println("See " + name + "/README.md for more.");
        return 0;
    }

    static Template findTemplate(String name) {
        return TEMPLATES.stream().filter(t -> t.name().equals(name)).findFirst().orElse(null);
    }

    static String templateList() {
        var sb = new StringBuilder();
        for (var t : TEMPLATES) {
            sb.append("  %-12s %s%n".formatted(t.name(), t.description()));
        }
        return sb.toString().stripTrailing();
    }

    /** Values for {{placeholders}}. The Deder version comes from the client: a release client creates projects
     * for its own release, other builds (early-access, local) use the early-access schema. */
    static Map<String, String> placeholderValues(String name, String pkg) throws IOException {
        var versions = new Properties();
        try (var in = resource("versions.properties")) {
            versions.load(in);
        }
        var values = new LinkedHashMap<String, String>();
        for (var key : versions.stringPropertyNames()) {
            values.put(key, versions.getProperty(key));
        }
        var clientVersion = DederCliClient.clientVersion();
        var isRelease = RELEASE.matcher(clientVersion).matches();
        values.put("dederSchemaUrl", "https://sake92.github.io/deder/config/"
                + (isRelease ? "v" + clientVersion : "early-access") + "/DederProject.pkl");
        if (isRelease) {
            values.put("dederPluginApiVersion", clientVersion);
        }
        values.put("name", name);
        values.put("package", pkg);
        values.put("className", className(name));
        return values;
    }

    /** my-cool_app -> MyCoolApp */
    static String className(String name) {
        var sb = new StringBuilder();
        for (var part : name.split("[-_]")) {
            if (!part.isEmpty()) {
                sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
            }
        }
        return sb.toString();
    }

    static String render(String text, Map<String, String> values) {
        var result = text;
        for (var entry : values.entrySet()) {
            result = result.replace("{{" + entry.getKey() + "}}", entry.getValue());
        }
        var leftover = result.indexOf("{{");
        if (leftover >= 0) {
            var end = result.indexOf("}}", leftover);
            throw new IllegalStateException("Unknown placeholder in template: "
                    + result.substring(leftover, end < 0 ? result.length() : end + 2));
        }
        return result;
    }

    private static boolean isEmpty(Path dir) throws IOException {
        try (var entries = Files.list(dir)) {
            return entries.findAny().isEmpty();
        }
    }

    private static InputStream resource(String path) throws IOException {
        var in = NewProject.class.getResourceAsStream(RESOURCE_DIR + path);
        if (in == null) {
            throw new IOException("Template file " + path + " is missing from the Deder client");
        }
        return in;
    }

    private static String readResource(String path) throws IOException {
        try (var in = resource(path)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static int fail(String message) {
        System.err.println(message);
        System.err.println("Run 'deder new --help' for usage.");
        return 1;
    }
}
