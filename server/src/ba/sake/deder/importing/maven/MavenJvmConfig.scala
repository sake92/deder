package ba.sake.deder.importing.maven

import java.io.StringReader
import java.util.Properties

/** JVM options that javac plugins like Error Prone need, from `.mvn/jvm.config`. Javac runs in the Deder server, so they
  * go to `JAVA_OPTS` in `.deder/server.properties`.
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

  /** Adds the options to `.deder/server.properties`.
    * @return
    *   what the user has to do
    */
  def importTo(projectRoot: os.Path): Option[String] = {
    val jvmConfig = projectRoot / ".mvn/jvm.config"
    val options = if os.exists(jvmConfig) then moduleAccessOptions(os.read(jvmConfig)) else Seq.empty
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
        s"Javac needs options from .mvn/jvm.config. Add them to `JAVA_OPTS` in .deder/server.properties and run `deder shutdown`: ${missing.mkString(" ")}"
      )
    else {
      val separator = if existing.isEmpty || existing.endsWith("\n") then "" else "\n"
      os.write.over(serverProperties, s"$existing${separator}JAVA_OPTS=${missing.mkString(" ")}\n", createFolders = true)
      Some(
        "Added the options that javac needs from .mvn/jvm.config to `JAVA_OPTS` in .deder/server.properties. " +
          "Run `deder shutdown` before you build, so that the server uses them."
      )
    }
  }
}
