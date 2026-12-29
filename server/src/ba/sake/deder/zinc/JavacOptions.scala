package ba.sake.deder.zinc

import java.lang.module.ModuleFinder

object JavacOptions {

  // options that javac and javadoc both have, each with a value: `--add-exports=X` or `--add-exports X`
  private val ModuleOptions = Set("--add-exports", "--add-reads", "--add-modules", "--limit-modules", "--patch-module")

  // javac rejects these with --release when they change a module of the JDK
  private val ReleaseConflicts = Set("--add-exports", "--add-reads", "--patch-module")

  private lazy val jdkModules: Set[String] = {
    val names = Set.newBuilder[String]
    ModuleFinder.ofSystem().findAll().forEach(m => names += m.descriptor().name())
    names.result()
  }

  /** Options that set the Java version: `--release`, or `-source` and `-target` like in Maven when `javacOptions` open up
    * internals of the JDK, which `--release` hides.
    */
  def forJavaVersion(javaVersion: String, javacOptions: Seq[String]): Seq[String] = {
    val changesJdkModule = moduleOptions(javacOptions).exists { (name, value) =>
      ReleaseConflicts(name) && jdkModules(value.takeWhile(c => c != '/' && c != '='))
    }
    if changesJdkModule then Seq("-source", javaVersion, "-target", javaVersion)
    else Seq("--release", javaVersion)
  }

  /** Adds debug info for local variables, like Maven, Gradle and scalac do: javac by default has only lines and file
    * names. Debuggers then don't show variables. Any `-g` option in `javacOptions` wins, e.g. `-g:none`.
    */
  def withDebugInfo(javacOptions: Seq[String]): Seq[String] =
    if javacOptions.exists(o => o == "-g" || o.startsWith("-g:")) then javacOptions
    else "-g" +: javacOptions

  /** How to fix a class that wasn't found because its JDK module isn't loaded by default, e.g. `jdk.incubator.vector`.
    * Zinc loads the compiled classes into the server's JVM, together with the types in their signatures.
    */
  def missingModuleHint(error: Throwable): Option[String] =
    error match {
      case e: NoClassDefFoundError =>
        val className = Option(e.getMessage).getOrElse("").replace('/', '.')
        val packageName = className.split('.').dropRight(1).mkString(".")
        moduleOfPackage.get(packageName).filterNot(ModuleLayer.boot().findModule(_).isPresent).map { module =>
          s"The code uses the JDK module `$module`, which the Deder server doesn't load by default. " +
            s"Add `--add-modules=$module` to `JAVA_OPTS` in `.deder/server.properties` and run `deder shutdown`."
        }
      case _ => None
    }

  private lazy val moduleOfPackage: Map[String, String] = {
    val modules = Map.newBuilder[String, String]
    ModuleFinder.ofSystem().findAll().forEach { m =>
      m.descriptor().packages().forEach(p => modules += p -> m.descriptor().name())
    }
    modules.result()
  }

  /** The options that javadoc needs to resolve the same modules and packages as javac. */
  def forJavadoc(javacOptions: Seq[String]): Seq[String] =
    moduleOptions(javacOptions).map((name, value) => s"$name=$value").distinct

  private def moduleOptions(options: Seq[String]): Seq[(String, String)] =
    options.zipAll(options.drop(1), "", "").flatMap { (option, next) =>
      option.split("=", 2) match {
        case Array(name, value) if ModuleOptions(name)           => Some(name -> value)
        case Array(name) if ModuleOptions(name) && next.nonEmpty => Some(name -> next)
        case _                                                   => None
      }
    }
}
