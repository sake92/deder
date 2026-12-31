package ba.sake.deder.importing.maven

import java.io.StringReader
import java.util.Properties

/** JVM options that javac plugins like Error Prone need, from `.mvn/jvm.config` and the options of
  * `maven-compiler-plugin`. Javac runs in the Deder server, so they go to `JAVA_OPTS` in `.deder/server.properties`.
  */
object MavenJvmConfig {

  private val moduleOptions = Set("--add-exports", "--add-opens", "--add-reads", "--add-modules")

  /** Options that open JDK modules, as `--name=value`. The others, like memory, are chosen for Maven. */
  private[maven] def moduleAccessOptions(jvmConfig: String): Seq[String] = {
    val words = jvmConfig.linesIterator.map(_.trim).filterNot(_.startsWith("#")).flatMap(_.split("\\s+")).filter(_.nonEmpty).toSeq
    words.zip(words.drop(1) ++ Seq("")).collect {
      case (name, value) if moduleOptions.contains(name) && value.nonEmpty => s"$name=$value"
      case (option, _) if moduleOptions.exists(name => option.startsWith(s"$name=")) => option
    }.distinct
  }

  /** JVM options for a forked javac, e.g. `-J--add-exports=...`, and the packages that javac opens for the code it
    * compiles, e.g. `--add-exports=...`: Zinc loads the compiled classes into the server.
    */
  private[maven] def compilerOptions(projects: Seq[PomProject]): Seq[String] =
    for
      project <- projects
      plugin <- project.plugin("maven-compiler-plugin").toSeq
      args = plugin.configElements("compilerArgs", "arg").flatMap(PomDom.text)
      (jvmArgs, javacArgs) = args.partition(_.startsWith("-J"))
      option <- jvmArgs.flatMap(a => moduleAccessOptions(a.stripPrefix("-J"))) ++
        // the server wouldn't start with an `--add-modules` for a module that it doesn't have
        moduleAccessOptions(javacArgs.mkString("\n")).filter(_.startsWith("--add-exports="))
    yield option

  /** Adds the options to `.deder/server.properties`.
    * @return
    *   what the user has to do
    */
  def importTo(projectRoot: os.Path, projects: Seq[PomProject] = Seq.empty): Option[String] = {
    val jvmConfig = projectRoot / ".mvn/jvm.config"
    val configOptions = if os.exists(jvmConfig) then moduleAccessOptions(os.read(jvmConfig)) else Seq.empty
    val options = (configOptions ++ compilerOptions(projects)).distinct
    val serverProperties = projectRoot / ".deder/server.properties"
    val existing = if os.exists(serverProperties) then os.read(serverProperties) else ""
    val properties = new Properties()
    properties.load(StringReader(existing))
    val javaOpts = Option(properties.getProperty("JAVA_OPTS"))
    // both forms are valid there
    val missing = options.diff(javaOpts.toSeq.flatMap(moduleAccessOptions))
    if missing.isEmpty then None
    else if javaOpts.nonEmpty then
      Some(
        s"Javac needs JVM options that the Maven build sets. Add them to `JAVA_OPTS` in .deder/server.properties and run `deder shutdown`: ${missing.mkString(" ")}"
      )
    else {
      val separator = if existing.isEmpty || existing.endsWith("\n") then "" else "\n"
      os.write.over(serverProperties, s"$existing${separator}JAVA_OPTS=${missing.mkString(" ")}\n", createFolders = true)
      Some(
        "Added the JVM options that the Maven build sets for javac to `JAVA_OPTS` in .deder/server.properties. " +
          "Run `deder shutdown` before you build, so that the server uses them."
      )
    }
  }
}
