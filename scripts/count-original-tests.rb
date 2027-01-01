# Runs the tests of a real project with its own build (Maven or sbt), and counts them,
# to compare with how many pass in Deder (./scripts/test-real-project.sh).
#
#   ruby scripts/count-original-tests.rb jsoup
#
# The projects are listed in real-projects.yaml. Failed tests are counted, but don't fail the script.
# It fails when something else in the build fails, because then some tests could be missing.
require "open3"
require "tmpdir"
require "yaml"

projects = YAML.load_file(File.join(__dir__, "real-projects.yaml"))
name = ARGV[0]
config = projects[name] or abort "Usage: #{$0} <project>, one of: #{projects.keys.join(", ")}"
maven = config["buildTool"] == "maven"

Counts = Struct.new(:run, :failed, :skipped) do
  def +(other)
    Counts.new(*to_a.zip(other.to_a).map(&:sum))
  end

  def to_s
    "#{run - failed - skipped} passed, #{failed} failed, #{skipped} skipped"
  end
end

# Prints the output while it runs, and returns it with the exit status
def run(*command, dir:)
  puts "=== #{command.join(" ")}"
  lines = []
  status = Open3.popen2e(*command, chdir: dir) do |stdin, out, process|
    stdin.close
    out.each_line { |line| line.scrub!; puts line; lines << line.gsub(/\e\[[0-9;]*[A-Za-z]/, "").chomp }
    process.value
  end
  [lines, status.success?]
end

# The summary of each Surefire run, by module. The lines of single test classes end with the elapsed time.
def maven_counts(lines)
  counts = Hash.new(Counts.new(0, 0, 0))
  mod = "?"
  lines.each do |line|
    mod = $1 if line =~ /--- \S*surefire\S* .*@ (\S+) ---/
    next unless line =~ /^(?:\[\w+\] )?Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)(?:, Flakes: \d+)?\s*$/
    counts[mod] += Counts.new($1.to_i, $2.to_i + $3.to_i, $4.to_i)
  end
  counts
end

# sbt's output has no total when a module has only ScalaTest tests, so this reads the XML reports
def sbt_reports(dir)
  Dir.glob("#{dir}/**/test-reports/**/*.xml", File::FNM_DOTMATCH)
end

def sbt_counts(dir, label)
  counts = Hash.new(Counts.new(0, 0, 0))
  sbt_reports(dir).each do |file|
    suite = File.read(file)[/<testsuite\s[^>]*>/] or next
    tests, failures, errors, skipped = %w[tests failures errors skipped].map { |a| suite[/\s#{a}="(\d+)"/, 1].to_i }
    mod = File.dirname(file).delete_prefix("#{dir}/").sub(%r{/?test-reports.*}, "")
    counts["#{mod} #{label}"] += Counts.new(tests, failures + errors, skipped)
  end
  counts
end

# lila doesn't compile with sbt's default of 1 GB. With `--server`, sbt 2 doesn't start a second process for the build.
ENV["SBT_OPTS"] ||= "-Xmx6G"

work_dir = Dir.mktmpdir("deder-original-", "/tmp")
dir = File.join(work_dir, name)
puts "Testing #{config["repo"]}@#{config["commit"]} in #{dir}"
system("git", "init", "-q", dir, exception: true)
system("git", "fetch", "-q", "--depth", "1", "https://github.com/#{config["repo"]}.git", config["commit"], chdir: dir, exception: true)
system("git", "checkout", "-q", "FETCH_HEAD", chdir: dir, exception: true)

counts = {}
broken = []
(config["originalTest"] || ["test"]).each do |args|
  if maven
    mvn = File.exist?(File.join(dir, "mvnw")) ? ["sh", "./mvnw"] : ["mvn"]
    lines, ok = run(*mvn, "-B", "-ntp", "-fae", "-Dmaven.test.failure.ignore=true", *args.split, dir: dir)
    broken += lines.grep(/^\[ERROR\]/).last(20) unless ok
    counts.merge!(maven_counts(lines))
  else
    sbt_reports(dir).each { |file| File.delete(file) } # the Scala versions share a directory
    # sbt 2 would take the results of tests it ran before from its cache, with fewer tests in the reports
    cache = "-Dsbt.global.localcache=#{File.join(work_dir, "sbt-cache")}"
    lines, ok = run("sbt", "--server", cache, "-Dsbt.color=false", "-Dsbt.supershell=false", args, dir: dir)
    # the failed tasks, e.g. "[error] (core / Test / test) sbt.TestsFailedException: Tests unsuccessful"
    failed_tasks = lines.grep(/^\[error\] \(.+\) /)
    other = failed_tasks.reject { |line| line.include?("TestsFailedException") }
    broken += other.empty? ? lines.last(20) : other if !ok && (failed_tasks.empty? || other.any?)
    counts.merge!(sbt_counts(dir, args))
  end
end

puts "=== Tests by module"
counts.each { |mod, count| puts "#{mod}: #{count}" if count.run > 0 }
puts "=== #{name}, original build: #{counts.values.reduce(Counts.new(0, 0, 0), :+)}"
abort "The build failed, so some tests may be missing:\n#{broken.join("\n")}" unless broken.empty?
abort "No tests were found" if counts.values.sum(&:run).zero?
