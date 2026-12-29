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
