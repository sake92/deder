package ba.sake.deder.compilation

import java.lang.module.{FindException, ModuleFinder}
import ba.sake.deder.zinc.JdkUtils

/** Support for Java modules, i.e. sources with a `module-info.java`. */
object JavaModules {

  /** The oldest Java version that has modules. */
  val MinJavaVersion = 9

  private val ModulePathOptions = Set("--module-path", "-p")

  def isModuleInfo(file: os.Path): Boolean = file.last == "module-info.java"

  private val SourceVersionOptions = Set("--release", "-source", "--source")

  /** Whether javac can compile `module-info.java` for the module's Java version, together with the other sources. */
  def isSupportedBy(javaVersion: Option[String], javacOptions: Seq[String]): Boolean = {
    val fromOptions = javacOptions.zip(javacOptions.drop(1)).collectFirst {
      case (name, version) if SourceVersionOptions(name) => version
    }
    javaVersion.orElse(fromOptions).forall(JdkUtils.getVersion(_) >= MinJavaVersion)
  }

  /** The `--module-path` option with the modules of the classpath. A module sees only those: the classes on the classpath
    * are hidden from it. Nothing if `javacOptions` already have it.
    */
  def modulePathOptions(classpath: Seq[os.Path], javacOptions: Seq[String]): Seq[String] = {
    val modules = classpath.filter(isModule)
    val isConfigured = javacOptions.exists(o => ModulePathOptions.contains(o) || o.startsWith("--module-path="))
    if isConfigured || modules.isEmpty then Seq.empty
    else Seq("--module-path", modules.mkString(java.io.File.pathSeparator))
  }

  /** Any JAR can be a module, but javac fails if it can't make a module name from the file name, e.g. `foo_3-1.0.jar`. */
  private def isModule(entry: os.Path): Boolean =
    if os.isDir(entry) then os.exists(entry / "module-info.class")
    else
      entry.ext == "jar" && os.exists(entry) &&
      (try !ModuleFinder.of(entry.toNIO).findAll().isEmpty
      catch case _: FindException => false)
}
