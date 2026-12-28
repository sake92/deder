package ba.sake.deder.plugin

import ba.sake.deder.plugin.internal.DataClass

/** What [[TaskContext.runSubprocess]] runs, and how. */
final class SubprocessRequest private (
    val command: Seq[String],
    val envVars: Map[String, String]
) extends DataClass {

  /** Added to the client's environment. None by default. */
  def withEnvVars(envVars: Map[String, String]): SubprocessRequest = new SubprocessRequest(command, envVars)

  protected def fields: Product = (command, envVars)

  // no values of environment variables, they can hold secrets
  override def toString: String =
    s"SubprocessRequest(${command.mkString(" ")}, envVars = ${envVars.keys.mkString(", ")})"
}

object SubprocessRequest {

  /** @param command
    *   the program and its arguments
    */
  def apply(command: Seq[String]): SubprocessRequest = new SubprocessRequest(command, Map.empty)
}

/** What [[TaskContext.fetchDependencies]] downloads. */
final class FetchRequest private (val dependencies: Seq[Dependency]) extends DataClass {

  protected def fields: Product = Tuple1(dependencies)

  override def toString: String = s"FetchRequest(${dependencies.mkString(", ")})"
}

object FetchRequest {
  def apply(dependencies: Seq[Dependency]): FetchRequest = new FetchRequest(dependencies)
}
