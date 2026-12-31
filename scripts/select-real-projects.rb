# Prints which projects of real-projects.yaml the "Real projects" workflow runs, as a JSON list.
#
#   ruby scripts/select-real-projects.rb                       all of them
#   ruby scripts/select-real-projects.rb --only "guava netty"  these
#   ruby scripts/select-real-projects.rb --changed-since REF   those affected by the changes since the commit REF
require "json"
require "open3"
require "yaml"

LIST = "scripts/real-projects.yaml"
IMPORTING = "server/src/ba/sake/deder/importing/"
projects = YAML.load_file(LIST)

def git(*args)
  out, status = Open3.capture2("git", *args)
  abort "git #{args.join(" ")} failed" unless status.success?
  out
end

def affected(projects, file, base)
  case file
  when LIST
    before = YAML.load(git("show", "#{base}:#{LIST}"))
    projects.keys.select { |name| projects[name] != before[name] }
  when %r{\Aexamples/real-world/([^/]+)/} then projects.keys & [$1]
  when %r{\A#{IMPORTING}(sbt|maven)/} then projects.keys.select { |name| projects[name]["buildTool"] == $1 }
  when %r{\A#{IMPORTING}scalacli/}, "examples/real-world/README.md" then []
  when %r{\A#{IMPORTING}}, "scripts/test-real-project.sh", "scripts/select-real-projects.rb",
       ".github/workflows/real-projects.yaml" then projects.keys
  else [] # the workflow doesn't start for other files
  end
end

option, value = ARGV
selected =
  case option
  when nil then projects.keys
  when "--only"
    unknown = value.split - projects.keys
    abort "Unknown projects: #{unknown.join(", ")}" unless unknown.empty?
    value.split
  when "--changed-since"
    files = git("diff", "--name-only", value).split("\n")
    projects.keys & files.flat_map { |file| affected(projects, file, value) }
  else abort "Unknown option: #{option}"
  end
puts selected.to_json
