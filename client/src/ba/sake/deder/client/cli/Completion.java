package ba.sake.deder.client.cli;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * The parts of `deder complete` that need no project, so they run without a server:
 * - `-o` prints the shell's completion script (static, the same for every project)
 * - `-c` completes the command name (first word) itself; the rest needs a project, so inside one
 *   the server completes modules, tasks, flags etc. and outside one there is nothing to complete
 */
public final class Completion {

    private Completion() {}

    /** Outcome of handling `deder complete` locally. */
    public record Result(String output, int exitCode) {}

    /**
     * Handles `deder complete <args>` without a server if it can.
     * Returns null when the server has to answer (completing past the command name inside a project).
     */
    public static Result handleLocally(List<String> args, boolean inProject) {
        var options = Options.parse(args);
        if (options.error() != null) {
            return inProject ? null : new Result(options.error(), 1); // the server reports it in its own words
        }
        if (options.output()) {
            var script = SCRIPTS.get(options.shell());
            if (script == null) {
                return new Result("Unknown shell '" + options.shell() + "', expected one of: " + String.join(", ", SHELLS), 1);
            }
            return new Result(script, 0);
        }
        if (options.commandLine() == null) {
            if (inProject) return null;
            return new Result("Missing argument: -c --command-line <str> (or -o to print the completion script)", 1);
        }
        var commandNames = completeCommand(options.commandLine(), options.cursorPos());
        if (commandNames != null) return new Result(String.join(" ", commandNames), 0);
        return inProject ? null : new Result("", 0);
    }

    /** Completes the command name (first word after `deder`); null when the cursor is past it. */
    static List<String> completeCommand(String commandLine, int cursorPos) {
        var beforeCursor = cursorPos >= 0 && cursorPos < commandLine.length()
                ? commandLine.substring(0, cursorPos) : commandLine;
        var words = Arrays.stream(beforeCursor.trim().split("\\s+")).filter(w -> !w.isEmpty()).toList();
        var typingNewWord = beforeCursor.isEmpty() || Character.isWhitespace(beforeCursor.charAt(beforeCursor.length() - 1));
        var wordIndex = typingNewWord ? words.size() : words.size() - 1;
        if (wordIndex > 1) return null;
        if (wordIndex < 1) return List.of();
        var prefix = typingNewWord ? "" : words.get(wordIndex);
        return DederCliClient.COMMANDS.stream().filter(c -> c.startsWith(prefix)).toList();
    }

    private record Options(String shell, String commandLine, int cursorPos, boolean output, String error) {

        static Options parse(List<String> args) {
            String shell = null;
            String commandLine = null;
            var cursorPos = -1;
            var output = false;
            for (var i = 0; i < args.size(); i++) {
                var arg = args.get(i);
                var eq = arg.indexOf('=');
                var name = arg.startsWith("--") && eq > 0 ? arg.substring(0, eq) : arg;
                String inlineValue = arg.startsWith("--") && eq > 0 ? arg.substring(eq + 1) : null;
                switch (name) {
                    case "-o", "--output" -> output = true;
                    case "-s", "--shell", "-c", "--command-line", "-p", "--cursor-pos" -> {
                        String value = inlineValue;
                        if (value == null) {
                            if (i + 1 >= args.size()) return error("Missing value for " + name);
                            value = args.get(++i);
                        }
                        switch (name) {
                            case "-s", "--shell" -> shell = value;
                            case "-c", "--command-line" -> commandLine = value;
                            default -> {
                                try {
                                    cursorPos = Integer.parseInt(value);
                                } catch (NumberFormatException e) {
                                    return error("Invalid cursor position: " + value);
                                }
                            }
                        }
                    }
                    default -> {
                        return error("Unknown argument: " + arg);
                    }
                }
            }
            if (shell == null) return error("Missing argument: -s --shell <" + String.join("|", SHELLS) + ">");
            return new Options(shell, commandLine, cursorPos, output, null);
        }

        private static Options error(String message) {
            return new Options(null, null, -1, false, message);
        }
    }

    private static final List<String> SHELLS = List.of("bash", "zsh", "fish", "powershell");

    // keep in sync with the server's TabCompleter scripts, which older clients still request
    private static final Map<String, String> SCRIPTS = Map.of(
            "bash", """
                    _deder_completion() {
                        local cur line point completions
                        cur="${COMP_WORDS[COMP_CWORD]}"
                        line="${COMP_LINE}"
                        point="${COMP_POINT}"
                        completions=$(deder complete -s bash -c "$line" -p "$point" 2>/dev/null)
                        COMPREPLY=( $(compgen -W "$completions" -- "$cur") )
                        # clean up if no matches were found to prevent default file completion
                        [[ -z "$COMPREPLY" ]] && COMPREPLY=()
                    }

                    complete -F _deder_completion deder
                    """,
            "zsh", """
                    #compdef deder

                    _deder_completion() {
                        local -a completions
                        local raw_output
                        raw_output=$(deder complete -s zsh -c "${(j: :)words}" -p "$CURSOR" 2>/dev/null)
                        completions=(${(s: :)raw_output})
                        if (( ${#completions} > 0 )); then
                            compadd -a completions
                        fi
                    }

                    _deder_completion "$@"
                    """,
            "powershell", """
                    Register-ArgumentCompleter -Native -CommandName deder -ScriptBlock {
                        param($wordToComplete, $commandAst, $cursorPosition)
                        $line = $commandAst.ToString()
                        $completions = deder complete -s powershell -c "$line" -p $cursorPosition 2>$null
                        if ($completions) {
                            $completions -split "`n" | ForEach-Object {
                                [System.Management.Automation.CompletionResult]::new($_, $_, 'ParameterValue', $_)
                            }
                        }
                    }
                    """,
            "fish", """
                    function __deder_complete
                        set -l cmdline (commandline)
                        set -l cursor (commandline -C)
                        deder complete -s fish -c "$cmdline" -p $cursor 2>/dev/null
                    end

                    complete -c deder -f -a "(__deder_complete)"
                    """);
}
