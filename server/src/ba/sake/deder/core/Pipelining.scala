package ba.sake.deder.core

/** Zinc build pipelining: a module writes a JAR with its signatures (TASTy or pickles) once its types are known, and
  * modules that depend on it start compiling against that JAR, instead of waiting for its class files.
  *
  * Enabled per module with `zincOptions.pipelining`, for the module that writes the JAR. Neither that module nor the
  * dependent one can have Java sources: javac needs class files.
  */
object Pipelining {

  def isSupported(scalaVersion: String, sources: Seq[DederPath]): Boolean =
    supportsVersion(scalaVersion) && sources.forall(_.path.last.endsWith(".scala"))

  /** Compilers with `-Ypickle-write` that Zinc can use. */
  private[core] def supportsVersion(scalaVersion: String): Boolean =
    scalaVersion.split("[.-]").toList.map(_.toIntOption) match {
      case Some(3) :: Some(minor) :: _             => minor >= 5
      case Some(2) :: Some(13) :: _                => true
      case Some(2) :: Some(12) :: Some(patch) :: _ => patch >= 13
      case _                                       => false
    }

  /** Whether a compiler can read the early output of another one. Scala 3 reads Scala 2 signatures only from class
    * files, and the other way around.
    */
  def isCompatible(a: String, b: String): Boolean = {
    def binaryVersion(v: String) = if v.startsWith("3.") then "3" else v.split('.').take(2).mkString(".")
    binaryVersion(a) == binaryVersion(b)
  }
}
