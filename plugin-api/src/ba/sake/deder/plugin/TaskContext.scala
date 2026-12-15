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

  /** The module the task runs for. */
  def module: DederModule

  /** The whole parsed project config. */
  def project: DederProject

  /** Absolute path of the project root. */
  def projectRoot: os.Path

  /** Results of the dependencies, e.g. `val (classpath, mainClass) = ctx.depResults`. */
  def depResults: TaskDepResults[Deps]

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

  /** Asks the client to run a process in its terminal, e.g. an interactive app, once the task finishes. */
  def runSubprocess(command: Seq[String], envVars: Map[String, String]): Unit

  /** Downloads dependencies with their transitive dependencies from the project's repositories, returning the
    * files.
    */
  def fetchDependencies(dependencies: Seq[Dependency]): Seq[os.Path]
}
