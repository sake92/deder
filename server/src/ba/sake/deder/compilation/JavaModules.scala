package ba.sake.deder.compilation

import java.lang.module.{FindException, ModuleDescriptor, ModuleFinder}
import scala.annotation.tailrec
import scala.jdk.CollectionConverters.*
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

  /** The `--module-path` option with the modules of the classpath that `moduleInfos` require, also through other modules.
    * A module sees only those: the classes on the classpath are hidden from it. The other JARs stay out, like in Maven:
    * javac fails if two modules have the same package, even if they aren't required. Nothing if `javacOptions` already
    * have a module path.
    */
  def modulePathOptions(classpath: Seq[os.Path], javacOptions: Seq[String], moduleInfos: Seq[os.Path]): Seq[String] = {
    val isConfigured = javacOptions.exists(o => ModulePathOptions.contains(o) || o.startsWith("--module-path="))
    val required = moduleInfos.flatMap(f => requiredModules(os.read(f))) ++ addedModules(javacOptions)
    val modules =
      if isConfigured then Seq.empty
      else {
        val available = classpath.flatMap(entry => findModule(entry).map(entry -> _))
        if required.contains(AllModules) then available.map(_._1) else withRequired(available, required.toSet)
      }
    if modules.isEmpty then Seq.empty else Seq("--module-path", modules.mkString(java.io.File.pathSeparator))
  }

  /** The options for a `module-info.java` in the sources of one version of a multi-release JAR. The module's other
    * classes are compiled already, `--patch-module` makes them a part of the module.
    */
  def versionOptions(
      classpath: Seq[os.Path],
      javacOptions: Seq[String],
      moduleInfos: Seq[os.Path],
      moduleClassesDirs: Seq[os.Path]
  ): Seq[String] =
    moduleInfos.flatMap(f => moduleName(os.read(f))).headOption.toSeq.flatMap { name =>
      modulePathOptions(classpath, javacOptions, moduleInfos) ++
        Seq("--patch-module", s"$name=${moduleClassesDirs.mkString(java.io.File.pathSeparator)}")
    }

  private val AllModules = "ALL-MODULE-PATH"
  private val CommentRegex = """(?s)/\*.*?\*/|//[^\n]*""".r
  private val RequiresRegex = """\brequires\s+(?:(?:static|transitive)\s+)*([\w.]+)\s*;""".r

  private val ModuleNameRegex = """\bmodule\s+([\w.]+)\s*\{""".r

  private[compilation] def moduleName(moduleInfo: String): Option[String] =
    ModuleNameRegex.findFirstMatchIn(CommentRegex.replaceAllIn(moduleInfo, " ")).map(_.group(1))

  private[compilation] def requiredModules(moduleInfo: String): Seq[String] =
    RequiresRegex.findAllMatchIn(CommentRegex.replaceAllIn(moduleInfo, " ")).map(_.group(1)).toSeq

  /** The modules in `--add-modules a,b` or `--add-modules=a,b`. */
  private def addedModules(javacOptions: Seq[String]): Seq[String] =
    (javacOptions.zip(javacOptions.drop(1)).collect { case ("--add-modules", names) => names } ++
      javacOptions.filter(_.startsWith("--add-modules=")).map(_.stripPrefix("--add-modules=")))
      .flatMap(_.split(","))

  private def withRequired(available: Seq[(os.Path, ModuleDescriptor)], names: Set[String]): Seq[os.Path] = {
    val byName = available.reverse.map((path, module) => module.name -> (path, module)).toMap // the first one wins
    @tailrec
    def resolve(names: Set[String], resolved: Set[String]): Set[String] = {
      val found = names.diff(resolved).filter(byName.contains)
      if found.isEmpty then resolved
      else resolve(found.flatMap(n => byName(n)._2.requires.asScala.map(_.name)), resolved ++ found)
    }
    val paths = resolve(names, Set.empty).map(byName(_)._1)
    available.map(_._1).filter(paths.contains)
  }

  /** Any JAR can be a module, but not if there's no module name in its file name, e.g. `foo_3-1.0.jar`. */
  private def findModule(entry: os.Path): Option[ModuleDescriptor] = {
    val canBeModule =
      if os.isDir(entry) then os.exists(entry / "module-info.class") else entry.ext == "jar" && os.exists(entry)
    if canBeModule then
      try ModuleFinder.of(entry.toNIO).findAll().asScala.headOption.map(_.descriptor)
      catch case _: FindException => None
    else None
  }
}
