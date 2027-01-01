package ba.sake.deder.compilation

import java.lang.module.{FindException, ModuleDescriptor, ModuleFinder}
import java.nio.charset.StandardCharsets
import javax.tools.{DiagnosticListener, JavaFileObject, ToolProvider}
import scala.annotation.tailrec
import scala.jdk.CollectionConverters.*
import com.sun.source.tree.{IdentifierTree, MemberSelectTree, RequiresTree, Tree}
import com.sun.source.util.JavacTask
import ba.sake.deder.core.DederException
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
    val required = moduleInfos.flatMap(parse(_)).flatMap(_.requires) ++ addedModules(javacOptions)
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
    moduleInfos.flatMap(parse(_)).headOption.toSeq.flatMap { case ModuleInfo(name, _) =>
      modulePathOptions(classpath, javacOptions, moduleInfos) ++
        Seq("--patch-module", s"$name=${moduleClassesDirs.mkString(java.io.File.pathSeparator)}")
    }

  private val AllModules = "ALL-MODULE-PATH"

  /** The name and the required modules of a `module-info.java`. */
  private[compilation] case class ModuleInfo(name: String, requires: Seq[String])

  /** Only parses the file, so the required modules don't have to exist. Syntax errors are ignored here, the compilation
    * reports them. None if there's no module declaration.
    */
  private[compilation] def parse(moduleInfo: os.Path): Option[ModuleInfo] = {
    val compiler = Option(ToolProvider.getSystemJavaCompiler)
      .getOrElse(throw DederException("No Java compiler found, Deder server must run on a JDK, not a JRE"))
    val fileManager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)
    try {
      val ignoreErrors: DiagnosticListener[JavaFileObject] = _ => ()
      val files = fileManager.getJavaFileObjects(moduleInfo.toNIO)
      val task = compiler
        .getTask(null, fileManager, ignoreErrors, java.util.List.of("-proc:none"), null, files)
        .asInstanceOf[JavacTask]
      task.parse().asScala.headOption.flatMap(unit => Option(unit.getModule)).map { module =>
        val requires = module.getDirectives.asScala.collect { case r: RequiresTree => qualifiedName(r.getModuleName) }
        ModuleInfo(qualifiedName(module.getName), requires.toSeq)
      }
    } finally fileManager.close()
  }

  /** Not just `tree.toString`, which escapes non-ASCII letters. */
  private def qualifiedName(tree: Tree): String = tree match {
    case select: MemberSelectTree   => s"${qualifiedName(select.getExpression)}.${select.getIdentifier}"
    case identifier: IdentifierTree => identifier.getName.toString
    case other                      => other.toString // a syntax error
  }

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
