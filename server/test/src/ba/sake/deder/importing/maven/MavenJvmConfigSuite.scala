package ba.sake.deder.importing.maven

import munit.FunSuite

class MavenJvmConfigSuite extends FunSuite {

  private val jvmConfig =
    """|# for Error Prone
       |-Xmx2g --add-exports jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED
       |--add-opens=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED
       |""".stripMargin

  private val options = Seq(
    "--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
    "--add-opens=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED"
  )

  /** Imports with the given server.properties, and returns the message and the new server.properties. */
  private def imported(jvmConfig: Option[String], serverProperties: Option[String]): (Option[String], Option[String]) = {
    val root = os.temp.dir()
    val propertiesFile = root / ".deder/server.properties"
    jvmConfig.foreach(os.write(root / ".mvn/jvm.config", _, createFolders = true))
    serverProperties.foreach(os.write(propertiesFile, _, createFolders = true))
    val message = MavenJvmConfig.importTo(root)
    (message, Option.when(os.exists(propertiesFile))(os.read(propertiesFile)))
  }

  test("options that open JDK modules are added to JAVA_OPTS") {
    val line = s"JAVA_OPTS=${options.mkString(" ")}\n"
    val (message, properties) = imported(Some(jvmConfig), None)
    assert(clue(message).exists(_.contains("deder shutdown")))
    assertEquals(properties, Some(line))
    assertEquals(imported(Some(jvmConfig), Some("logLevel=INFO"))._2, Some(s"logLevel=INFO\n$line"))
  }

  test("an existing JAVA_OPTS isn't changed") {
    val incomplete = s"JAVA_OPTS=-Xmx1g ${options.head}\n"
    val (message, properties) = imported(Some(jvmConfig), Some(incomplete))
    assert(clue(message).exists(m => m.contains(options.last) && !m.contains(options.head)))
    assertEquals(properties, Some(incomplete))

    val complete = s"JAVA_OPTS=${options.map(_.replaceFirst("=", " ")).mkString(" ")}\n"
    assertEquals(imported(Some(jvmConfig), Some(complete)), (None, Some(complete)))
  }

  test("the -J options of maven-compiler-plugin are added to JAVA_OPTS") {
    val args = options.map(o => s"<arg>-J$o</arg>").mkString + "<arg>-J-Xmx2g</arg><arg>-Xlint</arg>"
    val pom =
      s"""<project><groupId>a</groupId><artifactId>b</artifactId><version>1</version><build><plugins><plugin>
         |<artifactId>maven-compiler-plugin</artifactId>
         |<configuration><compilerArgs>$args</compilerArgs></configuration>
         |</plugin></plugins></build></project>""".stripMargin
    val root = os.temp.dir()
    assert(MavenJvmConfig.importTo(root, EffectivePom.parse(pom)).isDefined)
    assertEquals(os.read(root / ".deder/server.properties"), s"JAVA_OPTS=${options.mkString(" ")}\n")
  }

  test("--add-exports of maven-compiler-plugin are added to JAVA_OPTS, --add-modules not") {
    val pom =
      s"""<project><groupId>a</groupId><artifactId>b</artifactId><version>1</version><build><plugins><plugin>
         |<artifactId>maven-compiler-plugin</artifactId>
         |<configuration><compilerArgs><arg>${options.head}</arg><arg>--add-modules</arg><arg>org.x</arg></compilerArgs></configuration>
         |</plugin></plugins></build></project>""".stripMargin
    val root = os.temp.dir()
    assert(MavenJvmConfig.importTo(root, EffectivePom.parse(pom)).isDefined)
    assertEquals(os.read(root / ".deder/server.properties"), s"JAVA_OPTS=${options.head}\n")
  }

  test("nothing is written without such options") {
    assertEquals(imported(None, None), (None, None))
    assertEquals(imported(Some("-Xmx2g\n"), None), (None, None))
  }
}
