package ba.sake.deder.plugin

import ba.sake.deder.config.DederProject
import ba.sake.deder.config.DederProject.DederModule

/** Results of the tasks a task depends on, in [[TaskBuilder.dependsOn]] order. */
type TaskDepResults[Deps <: Tuple] <: Tuple = Deps match {
  case EmptyTuple         => EmptyTuple
  case TaskRef[t] *: rest => t *: TaskDepResults[rest]
}

/** What a task gets when it executes, for one module.
  *
  * Implemented by Deder, not by plugins: Deder may add methods to it in any release.
  */
trait TaskContext[Deps <: Tuple] {

  /** Result type of the task. */
  type Result

  /** The module the task runs for. */
  def module: DederModule

  /** The whole parsed project config. */
  def project: DederProject

  /** Absolute path of the project root. */
  def projectRoot: os.Path

  /** Results of the dependencies, e.g. `val (classpath, mainClass) = ctx.depResults`. */
  def depResults: TaskDepResults[Deps]

  /** Results of this same task in the modules this module depends on, for a task built with
    * [[TaskBuilder.withTransitive]] (empty otherwise). Grouped by depth, nearest modules first: the first group holds
    * the direct module dependencies. A module reachable along several paths can appear more than once. Only modules
    * reached through modules that have the task are included.
    */
  def transitiveResults: Seq[Seq[Result]]

  /** Arguments passed on the command line, e.g. `deder exec -t mytask -- a b`. */
  def args: Seq[String]

  /** Whether the task runs in watch mode. */
  def watch: Boolean

  /** This task's own output directory, `.deder/out/<module>/<task>`. It may not exist yet. */
  def out: os.Path

  /** Logs to the client and the server log, prefixed with the module id. */
  def log: Logger

  /** Prints raw text to the client. */
  def output(text: String): Unit

  /** Asks the client to run a process in its terminal, e.g. an interactive app. Call it last in the task: outside watch
    * mode the client exits with the process, so logs, output and the task's result sent after this are not shown.
    */
  def runSubprocess(request: SubprocessRequest): Unit

  /** Downloads dependencies with their transitive dependencies from the project's repositories, returning the
    * files.
    */
  def fetchDependencies(request: FetchRequest): Seq[os.Path]

  /** Only for plugins compiled against Deder 0.28.0 or older. Remove it when Deder's own build uses newer plugins. */
  @deprecated("Use fetchDependencies(FetchRequest(dependencies))", "0.28.1")
  def fetchDependencies(dependencies: Seq[Dependency]): Seq[os.Path] = fetchDependencies(FetchRequest(dependencies))

  /** Runs the module's tests in forked JVMs, like the `test` task, but with the given runtime classpath, e.g. one with
    * instrumented classes. Uses the module's test settings (`forkEnv`, `testParallelism`, `maxTestForks`, JUnit XML
    * reports) and its `jvmOptions` and `javaHome`. Only for JVM test modules.
    */
  def runTests(request: TestRequest): TestResults

  /** Compiles Scala and Java sources with Deder's own compiler (Zinc), e.g. instrumented or generated copies of a
    * module's sources. It can be called many times in one task, also for the sources of another module.
    *
    * Every call compiles all the sources: nothing is reused from the previous one. Javac runs from the `javaHome` of
    * the task's module. Compile errors are returned, not thrown, and nothing is shown to the user, so report
    * them yourself. Throws when a compiler crashes without reporting an error, and when the user cancels the request.
    * Call it on the thread the task runs on, otherwise it can't be cancelled and doesn't know the project.
    */
  def compile(request: CompileRequest): CompileResult
}
