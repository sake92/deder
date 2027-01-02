package ba.sake.deder.importing.maven

import munit.FunSuite
import ba.sake.deder.importing.common.DederPklRenderer
import ba.sake.deder.core.{ProjectContext, ServerNotification, ServerNotificationsLogger}

class MavenImporterSuite extends FunSuite {

  private val root = os.Path("/work/demo")

  private def project(artifactId: String, dir: String, body: String, packaging: String = "jar"): String = {
    val base = if dir.isEmpty then root else root / os.RelPath(dir)
    s"""<project xmlns="http://maven.apache.org/POM/4.0.0">
       |  <groupId>com.example</groupId>
       |  <artifactId>$artifactId</artifactId>
       |  <version>1.0.0</version>
       |  <packaging>$packaging</packaging>
       |  $body
       |  <build>
       |    <sourceDirectory>$base/src/main/java</sourceDirectory>
       |    <testSourceDirectory>$base/src/test/java</testSourceDirectory>
       |    <resources><resource><directory>$base/src/main/resources</directory></resource></resources>
       |    <testResources><testResource><directory>$base/src/test/resources</directory></testResource></testResources>
       |    <directory>$base/target</directory>
       |    BUILD_PLUGINS
       |  </build>
       |</project>""".stripMargin
  }

  private def withPlugins(projectXml: String, plugins: String): String =
    projectXml.replace("BUILD_PLUGINS", s"<plugins>$plugins</plugins>")

  private def noPlugins(projectXml: String): String = projectXml.replace("BUILD_PLUGINS", "")

  private def projects(ps: String*): String = ps.mkString("<projects>\n", "\n", "\n</projects>")

  private def analyze(xml: String): (MavenBuild, MavenProjectAnalyzer) = {
    val analyzer = new MavenProjectAnalyzer(root)
    (analyzer.analyze(EffectivePom.parse(xml)), analyzer)
  }

  private val multiModuleXml = projects(
    noPlugins(
      project(
        "parent",
        "",
        """<repositories>
          |  <repository><id>jitpack</id><url>https://jitpack.io</url></repository>
          |  <repository><id>central</id><url>https://repo.maven.apache.org/maven2</url></repository>
          |</repositories>""".stripMargin,
        packaging = "pom"
      )
    ),
    withPlugins(
      project(
        "demo-core",
        "core",
        """<description>
          |    Core   stuff,
          |    "quoted"
          |</description>
          |<licenses><license><name>MIT</name><url>https://opensource.org/licenses/MIT</url></license></licenses>
          |<developers>
          |  <developer><id>jd</id><name>John Doe</name><email>jd@example.com</email></developer>
          |  <developer><name>No Email</name></developer>
          |</developers>
          |<properties><maven.compiler.source>1.8</maven.compiler.source></properties>
          |<distributionManagement>
          |  <repository><id>nexus</id><url>https://nexus.example.com/releases</url></repository>
          |</distributionManagement>
          |<dependencies>
          |  <dependency>
          |    <groupId>com.google.guava</groupId><artifactId>guava</artifactId><version>33.2.1-jre</version>
          |    <exclusions><exclusion><groupId>com.google.code.findbugs</groupId><artifactId>jsr305</artifactId></exclusion></exclusions>
          |  </dependency>
          |  <dependency><groupId>org.projectlombok</groupId><artifactId>lombok</artifactId><version>1.18.34</version><scope>provided</scope></dependency>
          |  <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>5.10.2</version><scope>test</scope></dependency>
          |</dependencies>""".stripMargin
      ),
      """<plugin>
        |  <artifactId>maven-compiler-plugin</artifactId>
        |  <configuration>
        |    <compilerArgs><arg>-Xlint:all</arg></compilerArgs>
        |    <parameters>true</parameters>
        |    <annotationProcessorPaths>
        |      <path><groupId>org.projectlombok</groupId><artifactId>lombok</artifactId><version>1.18.34</version></path>
        |    </annotationProcessorPaths>
        |  </configuration>
        |</plugin>""".stripMargin
    ),
    withPlugins(
      project(
        "demo-app",
        "app",
        """<properties><maven.compiler.release>17</maven.compiler.release></properties>
          |<dependencies>
          |  <dependency><groupId>com.example</groupId><artifactId>demo-core</artifactId><version>1.0.0</version></dependency>
          |  <dependency><groupId>com.example</groupId><artifactId>demo-core</artifactId><version>1.0.0</version><type>test-jar</type><scope>test</scope></dependency>
          |  <dependency><groupId>org.postgresql</groupId><artifactId>postgresql</artifactId><version>42.7.3</version><scope>runtime</scope></dependency>
          |  <dependency><groupId>junit</groupId><artifactId>junit</artifactId><version>4.13.2</version><scope>test</scope></dependency>
          |</dependencies>""".stripMargin
      ),
      """<plugin>
        |  <artifactId>maven-jar-plugin</artifactId>
        |  <executions><execution><configuration>
        |    <archive><manifest><mainClass>demo.Main</mainClass></manifest></archive>
        |  </configuration></execution></executions>
        |</plugin>""".stripMargin
    )
  )

  test("renders a multi-module Java build") {
    val (build, analyzer) = analyze(multiModuleXml)
    assertEquals(
      MavenPklRenderer.render(build),
      s"""amends "@deder/DederProject.pkl"
         |
         |repositories {
         |  new MavenRepository { url = "https://jitpack.io" }
         |}
         |
         |local const demoCore = new CreateJavaModules {
         |  root = "core"
         |  id = "demo-core"
         |  layout = "maven"
         |  template = new JavaModule {
         |    javaVersion = "8"
         |    javacOptions {
         |      "-Xlint:all"
         |      "-parameters"
         |    }
         |    deps {
         |      "com.google.guava:guava:33.2.1-jre,exclude=com.google.code.findbugs%jsr305"
         |    }
         |    compileOnlyDeps {
         |      "org.projectlombok:lombok:1.18.34"
         |    }
         |    javacAnnotationProcessorDeps {
         |      "org.projectlombok:lombok:1.18.34"
         |    }
         |    publish = true
         |    pomSettings {
         |      groupId = "com.example"
         |      artifactId = "demo-core"
         |      version = "1.0.0"
         |      description = "Core stuff, \\"quoted\\""
         |      licenses {
         |        new PomLicense { name = "MIT"; url = "https://opensource.org/licenses/MIT" }
         |      }
         |      developers {
         |        new PomDeveloper { id = "jd"; name = "John Doe"; email = "jd@example.com" }
         |        new PomDeveloper { name = "No Email" }
         |      }
         |    }
         |    publishTo = new MavenRepo { id = "nexus"; url = "https://nexus.example.com/releases" }
         |  }
         |  testTemplate = (template.asTest()) {
         |    testParallelism = 1
         |    deps {
         |      "org.junit.jupiter:junit-jupiter:5.10.2"
         |      "com.github.sbt.junit:jupiter-interface:0.16.0"
         |    }
         |  }
         |}.get
         |
         |local const demoApp = new CreateJavaModules {
         |  root = "app"
         |  id = "demo-app"
         |  layout = "maven"
         |  template = new JavaModule {
         |    javaVersion = "17"
         |    mainClass = "demo.Main"
         |    deps {
         |      "org.postgresql:postgresql:42.7.3"
         |    }
         |    moduleDeps {
         |      demoCore.main
         |    }
         |  }
         |  testTemplate = (template.asTest()) {
         |    testParallelism = 1
         |    deps {
         |      "junit:junit:4.13.2"
         |      "com.github.sbt:junit-interface:0.13.3"
         |    }
         |    moduleDeps {
         |      demoCore.test
         |    }
         |  }
         |}.get
         |
         |modules {
         |  demoCore.main
         |  demoCore.test
         |  demoApp.main
         |  demoApp.test
         |}
         |""".stripMargin
    )
    assertEquals(analyzer.warnings, Seq.empty)
    assertEquals(analyzer.dependenciesMapped, 5)
  }

  test("directories named like the defaults are kept, and tests don't get those of the main module") {
    def imported(main: String, tests: String) = {
      val xml = noPlugins(project("app", "app", "")).replace("/src/main/java<", s"/$main<").replace("/src/test/java<", s"/$tests<")
      MavenPklRenderer.render(analyze(projects(xml))._1)
    }
    val flat = imported("src", "test")
    assert(flat.contains("    sources {\n      \"src\"\n    }"), flat)
    assert(flat.contains("    sources = new Listing {\n      \"test\"\n    }"), flat)

    val testsInSrc = imported("code", "src")
    // the first "src" is the default one, which the layout replaces
    assert(testsInSrc.contains("    sources = new Listing {\n      \"src\"\n      \"src\"\n    }"), testsInSrc)

    val standardTests = imported("src", "src/test/java")
    assert(standardTests.contains("    sources = new Listing {}"), standardTests)
  }

  test("settings that modules have in common are written once") {
    def dependency(name: String, scope: String = "compile") =
      s"<dependency><groupId>org.example</groupId><artifactId>$name</artifactId><version>1</version><scope>$scope</scope></dependency>"
    def module(name: String, firstOption: String, deps: String*) = withPlugins(
      project(
        name,
        name,
        s"""<description>Demo</description>
           |<licenses><license><name>MIT</name><url>https://opensource.org/licenses/MIT</url></license></licenses>
           |<developers><developer><id>jd</id><name>John Doe</name><email>jd@example.com</email></developer></developers>
           |<properties><maven.compiler.release>17</maven.compiler.release></properties>
           |<dependencies>${deps.map(dependency(_)).mkString}
           |${Seq("t1", "t2", "t3", s"$name-testkit").map(dependency(_, "test")).mkString}</dependencies>""".stripMargin
      ),
      s"""<plugin>
         |  <artifactId>maven-compiler-plugin</artifactId>
         |  <configuration><compilerArgs>
         |    <arg>$firstOption</arg><arg>-Xlint:all</arg><arg>-Werror</arg><arg>-g</arg>
         |  </compilerArgs></configuration>
         |</plugin>
         |<plugin>
         |  <artifactId>maven-surefire-plugin</artifactId>
         |  <configuration><argLine>-Da=1 -Db=2 -Dc=3</argLine></configuration>
         |</plugin>""".stripMargin
    )
    val (build, _) = analyze(
      projects(
        module("one", "-parameters", "x"),
        module("two", "-parameters", "x", "y"),
        module("three", "-parameters", "z"),
        module("other", "-nowarn", "x")
      )
    )
    val pkl = MavenPklRenderer.render(build)
    val shared =
      """local const testJvmOptions: Listing<String> = new {
        |  "-Da=1"
        |  "-Db=2"
        |  "-Dc=3"
        |}
        |
        |local const basePomSettings = new PomSettings {
        |  groupId = "com.example"
        |  version = "1.0.0"
        |  description = "Demo"
        |  licenses {
        |    new PomLicense { name = "MIT"; url = "https://opensource.org/licenses/MIT" }
        |  }
        |  developers {
        |    new PomDeveloper { id = "jd"; name = "John Doe"; email = "jd@example.com" }
        |  }
        |}
        |
        |local const commonTemplate = new JavaModule {
        |  javaVersion = "17"
        |  javacOptions {
        |    "-parameters"
        |    "-Xlint:all"
        |    "-Werror"
        |    "-g"
        |  }
        |""".stripMargin
    assert(pkl.contains(shared), pkl)
    // options in another order aren't a part of the shared ones
    val other =
      """  template = (commonTemplate) {
        |    javacOptions = new Listing {
        |      "-nowarn"
        |      "-Xlint:all"
        |      "-Werror"
        |      "-g"
        |    }
        |""".stripMargin
    assert(pkl.contains(other), pkl)
    assert(pkl.contains("jvmOptions = testJvmOptions"), pkl)
    assert(pkl.contains("...commonTestDeps"), pkl)
    assert(pkl.contains("pomSettings = (basePomSettings) {\n      artifactId = \"two\"\n    }"), pkl)
  }

  test("maps a Scala module: scala-library is implied, _2.13 artifacts get ::, extra sources") {
    val xml = withPlugins(
      project(
        "scala-lib",
        "",
        """<dependencies>
          |  <dependency><groupId>org.scala-lang</groupId><artifactId>scala-library</artifactId><version>2.13.16</version></dependency>
          |  <dependency><groupId>org.typelevel</groupId><artifactId>cats-core_2.13</artifactId><version>2.12.0</version></dependency>
          |  <dependency><groupId>org.scalameta</groupId><artifactId>munit_2.13</artifactId><version>1.0.0</version><scope>test</scope></dependency>
          |  <dependency><groupId>com.example</groupId><artifactId>vendor</artifactId><version>1</version><scope>system</scope><systemPath>/work/demo/lib/vendor.jar</systemPath></dependency>
          |  <dependency><groupId>com.example</groupId><artifactId>tools</artifactId><version>1</version><scope>system</scope><systemPath>/opt/tools.jar</systemPath></dependency>
          |</dependencies>""".stripMargin
      ),
      """<plugin>
        |  <groupId>net.alchim31.maven</groupId><artifactId>scala-maven-plugin</artifactId>
        |  <configuration><args><arg>-deprecation</arg></args></configuration>
        |</plugin>
        |<plugin>
        |  <groupId>org.codehaus.mojo</groupId><artifactId>build-helper-maven-plugin</artifactId>
        |  <executions>
        |    <execution><goals><goal>add-source</goal></goals><configuration>
        |      <sources><source>src/main/extra</source><source>/work/demo/target/generated-sources/x</source></sources>
        |    </configuration></execution>
        |    <execution><goals><goal>add-test-source</goal></goals><configuration>
        |      <sources><source>src/test/extra</source></sources>
        |    </configuration></execution>
        |  </executions>
        |</plugin>""".stripMargin
    )
    val (build, analyzer) = analyze(xml)
    val m = build.modules.head
    assertEquals(m.root, ".")
    assertEquals(m.scalaVersion, Some("2.13.16"))
    assertEquals(m.scalacOptions, Seq("-deprecation"))
    assertEquals(m.deps, Seq("org.typelevel::cats-core:2.12.0"))
    assertEquals(m.testDeps, Seq("org.scalameta::munit:1.0.0"))
    assertEquals(m.jars, Seq("lib/vendor.jar"))
    assertEquals(m.extraSources, Seq("src/main/extra"))
    assertEquals(m.extraTestSources, Seq("src/test/extra"))
    assertEquals(analyzer.dependenciesFiltered, 1)
    assertEquals(
      analyzer.warnings,
      Seq("scala-lib: skipped system dependency com.example:tools:1: its JAR is not inside the module")
    )
    val pkl = MavenPklRenderer.render(build)
    assert(pkl.contains("local const scalaLib = new CreateScalaModules {"), pkl)
    assert(pkl.contains("template = new ScalaModule {\n    scalaVersion = \"2.13.16\""), pkl)
  }

  test("the module root as a resource directory is left out") {
    val xml = noPlugins(project("lib", "", ""))
      .replace("<resources>", s"<resources><resource><directory>$root</directory></resource>")
    val (build, _) = analyze(xml)
    assertEquals(build.modules.head.extraResources, Seq.empty)
  }

  test("JUnit that comes from another dependency is found in the test sources") {
    def testInterfaces(testSource: String, managedVersion: Option[String]): Seq[String] = {
      val dir = os.temp.dir()
      try {
        os.write(dir / "src/test/java/demo/MyTest.java", testSource, createFolders = true)
        val managed = managedVersion.fold("") { v =>
          s"""<dependencyManagement><dependencies><dependency>
             |<groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter-api</artifactId><version>$v</version>
             |</dependency></dependencies></dependencyManagement>""".stripMargin
        }
        val starter = """<dependencies><dependency>
                        |<groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-test</artifactId>
                        |<version>4.0.0</version><scope>test</scope>
                        |</dependency></dependencies>""".stripMargin
        val xml = noPlugins(project("app", "", managed + starter)).replace(root.toString, dir.toString)
        val build = new MavenProjectAnalyzer(dir).analyze(EffectivePom.parse(projects(xml)))
        build.modules.head.testDeps.filter(_.contains("-interface"))
      } finally os.remove.all(dir)
    }
    val jupiterTest = "package demo;\nimport org.junit.jupiter.api.Test;\nclass MyTest {}\n"
    assertEquals(testInterfaces(jupiterTest, Some("6.0.1")), Seq("com.github.sbt.junit:jupiter-interface:0.20.0"))
    assertEquals(testInterfaces(jupiterTest, None), Seq("com.github.sbt.junit:jupiter-interface:0.16.0"))
    assertEquals(
      testInterfaces("import org.junit.Test;\nclass MyTest {}\n", None),
      Seq("com.github.sbt:junit-interface:0.13.3")
    )
    assertEquals(testInterfaces("class NotATest {}\n", None), Seq.empty)
  }

  test("JUnit 3 and 4 tests next to JUnit 5 ones get the vintage engine when Surefire adds it") {
    def vintageEngine(testImport: String, jupiter: String, surefire: String, extraDeps: String = ""): Seq[String] = {
      val dir = os.temp.dir()
      try {
        os.write(dir / "src/test/java/demo/NewTest.java", "import org.junit.jupiter.api.Test;\nclass NewTest {}\n", createFolders = true)
        os.write(dir / "src/test/java/demo/OldTest.java", s"import $testImport;\nclass OldTest {}\n")
        val deps = s"""<dependencies><dependency>
                      |<groupId>org.junit.jupiter</groupId><artifactId>$jupiter</artifactId><version>6.0.1</version><scope>test</scope>
                      |</dependency>$extraDeps</dependencies>""".stripMargin
        val plugin = s"<plugin><artifactId>maven-surefire-plugin</artifactId><version>$surefire</version></plugin>"
        val xml = withPlugins(project("app", "", deps), plugin).replace(root.toString, dir.toString)
        val build = new MavenProjectAnalyzer(dir).analyze(EffectivePom.parse(projects(xml)))
        build.modules.head.testDeps.filter(_.contains("vintage"))
      } finally os.remove.all(dir)
    }
    val engine = Seq("org.junit.vintage:junit-vintage-engine:6.0.1")
    assertEquals(vintageEngine("junit.framework.TestCase", "junit-jupiter", "3.6.1"), engine)
    assertEquals(vintageEngine("org.junit.Test", "junit-jupiter", "3.6.1"), engine)
    assertEquals(vintageEngine("java.util.List", "junit-jupiter", "3.6.1"), Seq.empty)
    // older versions add it only together with the Jupiter engine
    assertEquals(vintageEngine("org.junit.Test", "junit-jupiter", "3.5.6"), Seq.empty)
    assertEquals(vintageEngine("org.junit.Test", "junit-jupiter-api", "3.5.6"), engine)
    val declared = """<dependency><groupId>org.junit.vintage</groupId><artifactId>junit-vintage-engine</artifactId>
                     |<version>6.0.1</version><scope>test</scope></dependency>""".stripMargin
    assertEquals(vintageEngine("org.junit.Test", "junit-jupiter", "3.6.1", declared), engine)
  }

  test("Surefire argLine becomes the test module's jvmOptions") {
    val xml = noPlugins(
      project(
        "lib",
        "",
        """<properties><argLine>-Xmx1G --add-opens java.base/java.lang=ALL-UNNAMED @{argLine} "-Dx=a b" -javaagent:${settings.localRepository}/a.jar</argLine></properties>"""
      )
    )
    val (build, analyzer) = analyze(xml)
    assertEquals(
      build.modules.head.testJvmOptions,
      Seq("-Xmx1G", "--add-opens", "java.base/java.lang=ALL-UNNAMED", "-Dx=a b")
    )
    assertEquals(
      analyzer.warnings,
      Seq(
        "Skipped -javaagent:${settings.localRepository}/a.jar in the argLine of maven-surefire-plugin (lib): can't resolve it. " +
          "Tests could need it, see `jvmOptions`."
      )
    )
  }

  test("Surefire system properties become -D, paths inside the project become relative to the module") {
    val xml = withPlugins(
      project("lib", "libs/lib", ""),
      s"""<plugin><artifactId>maven-surefire-plugin</artifactId>
         |  <configuration>
         |    <argLine>@$root/.mvn/jvm.config -javaagent:$root/libs/lib/agent.jar=x -Dother=$root-other/a -Dover=$root/a:$root/b</argLine>
         |    <systemPropertyVariables>
         |      <tail>8</tail><empty/><base>$root/libs/lib</base><late>$${late.value}</late>
         |    </systemPropertyVariables>
         |  </configuration>
         |</plugin>""".stripMargin
    )
    val (build, analyzer) = analyze(xml)
    assertEquals(
      build.modules.head.testJvmOptions,
      Seq(
        "@../../.mvn/jvm.config",
        "-javaagent:agent.jar=x",
        s"-Dother=$root-other/a",
        "-Dover=../../a:../../b",
        "-Dtail=8",
        "-Dempty=",
        "-Dbase=."
      )
    )
    assertEquals(
      analyzer.warnings,
      Seq("lib: skipped system property late of maven-surefire-plugin: can't resolve ${late.value}")
    )
  }

  test("Surefire environment variables become the test module's forkEnv") {
    val xml = withPlugins(
      project("lib", "", ""),
      """<plugin><artifactId>maven-surefire-plugin</artifactId><configuration><environmentVariables>
        |  <TEST>a "b"</TEST><LATE>${late.value}</LATE>
        |</environmentVariables></configuration></plugin>""".stripMargin
    )
    val (build, analyzer) = analyze(xml)
    assertEquals(build.modules.head.testEnv, Seq("TEST" -> "a \"b\""))
    assert(clue(MavenPklRenderer.render(build)).contains(
      """  testTemplate = (template.asTest()) {
        |    forkEnv {
        |      ["TEST"] = "a \"b\""
        |    }
        |  }""".stripMargin
    ))
    assertEquals(
      analyzer.warnings,
      Seq("lib: skipped environment variable LATE of maven-surefire-plugin: can't resolve ${late.value}")
    )
  }

  test("mainClass is the module's own, not that of another JAR or a tool of the build") {
    def mainClass(artifactId: String, plugin: String) =
      analyze(withPlugins(project("lib", "", ""), s"<plugin><artifactId>$artifactId</artifactId>$plugin</plugin>"))._1.modules.head.mainClass
    def jar(classifier: String) =
      s"""<executions><execution><id>x</id><phase>package</phase><goals><goal>jar</goal></goals><configuration>$classifier
         |<archive><manifest><mainClass>a.Main</mainClass></manifest></archive></configuration></execution></executions>""".stripMargin
    assertEquals(mainClass("maven-jar-plugin", jar("")), Some("a.Main"))
    assertEquals(mainClass("maven-jar-plugin", jar("<classifier>examples</classifier>")), None)

    def exec(phase: String) =
      s"<executions><execution><id>x</id>$phase<goals><goal>java</goal></goals><configuration><mainClass>a.Main</mainClass></configuration></execution></executions>"
    assertEquals(mainClass("exec-maven-plugin", "<configuration><mainClass>a.Main</mainClass></configuration>"), Some("a.Main"))
    assertEquals(mainClass("exec-maven-plugin", exec("")), Some("a.Main"))
    assertEquals(mainClass("exec-maven-plugin", exec("<phase>compile</phase>")), None)
    val shared = "<configuration><mainClass>a.Tool</mainClass></configuration>"
    assertEquals(mainClass("exec-maven-plugin", shared + "<executions><execution><id>x</id><phase>test</phase></execution></executions>"), None)
  }

  test("warns about excluded tests, resource filtering and relocations") {
    val dir = os.temp.dir()
    Seq("SlowTest", "FastTest", "slow/ATest", "AbstractSlowTest").foreach { name =>
      os.write(dir / "src/test/java/a" / os.SubPath(s"$name.java"), "", createFolders = true)
    }
    os.write(dir / "src/main/resources/v.properties", "version=${project.version}", createFolders = true)
    os.write(dir / "src/main/resources/app.properties", "url=${DB_URL} a@b.com")
    def warnings(surefire: String, filtering: Boolean = false) = {
      val xml = withPlugins(
        project("lib", "", ""),
        s"""<plugin><artifactId>maven-surefire-plugin</artifactId><configuration>$surefire</configuration></plugin>
           |<plugin><artifactId>maven-shade-plugin</artifactId><configuration><relocations>
           |  <relocation><pattern>com.google</pattern><shadedPattern>x.google</shadedPattern></relocation>
           |</relocations></configuration></plugin>""".stripMargin
      ).replaceFirst(
        "(?s)<resources>.*?</resources>",
        s"<resources><resource><directory>$dir/src/main/resources</directory><filtering>$filtering</filtering></resource></resources>"
      )
      val projects = EffectivePom.parse(xml).map(_.copy(
        buildDirectory = Some((dir / "target").toString), testSourceDirectory = Some((dir / "src/test/java").toString)))
      val analyzer = new MavenProjectAnalyzer(dir)
      analyzer.analyze(projects)
      analyzer.warnings
    }
    def excludes(pattern: String) = warnings(s"<excludes><exclude>$pattern</exclude></excludes>").filter(_.contains("excludes")).mkString
    assert(clue(excludes("**/SlowTest.java")).contains("excludes a.SlowTest, but"))
    assert(clue(excludes("SlowTest")).contains("deder exec -t test % '~a.SlowTest'"))
    assert(clue(excludes("a/slow/**")).contains("excludes a.slow.ATest, but"))
    assertEquals(excludes("**/*$*"), "")

    val test = "  @Test\n  void a() {}\n"
    os.write(dir / "src/test/java/a/BookExample.java", s"class BookExample {\n$test}")
    os.write(dir / "src/test/java/a/BaseExample.java", s"abstract class BaseExample {\n$test}")
    os.write(dir / "src/test/java/a/Helper.java", "class Helper {}")
    def skipped(surefire: String) = warnings(surefire).filter(_.contains("because of their names")).mkString
    assert(clue(skipped("")).contains("their names, a.BookExample, but"))
    assert(clue(skipped("")).contains("deder exec -t test % '~a.BookExample'"))
    assertEquals(skipped("<includes><include>**/*Example.java</include></includes>"), "")
    assertEquals(skipped("<excludes><exclude>**/*Example.java</exclude></excludes>"), "")

    assert(clue(warnings("<excludedGroups>slow</excludedGroups>")).exists(_.contains("excludedGroups of maven-surefire-plugin (slow)")))
    assert(clue(warnings("<excludedGroups>a, b</excludedGroups>")).exists(_.endsWith(" -- -- --exclude-tags=a,b")))
    assert(clue(warnings("<groups>a.Slow</groups>")).exists(_.contains("#framework-arguments")))

    assert(clue(warnings("", filtering = true)).exists(_.contains("in src/main/resources/v.properties, Deder doesn't")))
    val others = warnings("")
    assert(!others.exists(_.contains("placeholders")))
    assert(clue(others).exists(_.contains("`rule com.google.** x.google.@1`")))
  }

  test("warns about JAR filters, build steps, Kotlin and integration tests") {
    val dir = os.temp.dir()
    os.write(dir / "src/main/kotlin/a/K.kt", "class K", createFolders = true)
    os.write(dir / "src/test/java/a/AppIT.java", "class AppIT {}", createFolders = true)
    def execution(id: String, phase: String, goal: String, configuration: String = "") =
      s"<executions><execution><id>$id</id><phase>$phase</phase><goals><goal>$goal</goal></goals><configuration>$configuration</configuration></execution></executions>"
    val xml = withPlugins(
      project("lib", "", ""),
      s"""<plugin><artifactId>maven-jar-plugin</artifactId>
         |  ${execution("default-jar", "package", "jar", "<excludes><exclude>a/examples/**</exclude></excludes>")}
         |</plugin>
         |<plugin><artifactId>exec-maven-plugin</artifactId>${execution("codegen", "compile", "java")}</plugin>
         |<plugin><artifactId>maven-antrun-plugin</artifactId>${execution("off", "none", "run")}</plugin>
         |<plugin><artifactId>maven-failsafe-plugin</artifactId>${execution("it", "integration-test", "integration-test")}</plugin>""".stripMargin
    ).replace(root.toString, dir.toString)
    val analyzer = new MavenProjectAnalyzer(dir)
    analyzer.analyze(EffectivePom.parse(xml))
    assertEquals(
      analyzer.warnings,
      Seq(
        "lib: ignored excludes of maven-jar-plugin (a/examples/**): Deder puts all classes in the JAR",
        "lib: left out Kotlin sources: Deder compiles only Java and Scala",
        "lib: skipped execution 'codegen' of exec-maven-plugin, which Maven runs in the phase compile",
        "The `test` task also runs the integration tests (`*IT`) of lib. To leave them out, like `mvn test`: deder exec -t test % '~%IT'"
      )
    )
  }

  test("additional executions of the compiler and Surefire are skipped") {
    def execution(id: String, goal: String, configuration: String) =
      s"<execution><id>$id</id><goals><goal>$goal</goal></goals><configuration>$configuration</configuration></execution>"
    val xml = withPlugins(
      project("lib", "", "<properties><maven.compiler.release>21</maven.compiler.release></properties>"),
      s"""<plugin><artifactId>maven-compiler-plugin</artifactId><executions>
         |  ${execution("compile-java22", "compile", "<release>22</release><compilerArgs><arg>-Xextra</arg></compilerArgs>")}
         |  ${execution("default-compile", "compile", "<compilerArgs><arg>-Xlint</arg></compilerArgs>")}
         |</executions></plugin>
         |<plugin><artifactId>maven-surefire-plugin</artifactId><executions>
         |  ${execution("zero-threads", "test", "<systemPropertyVariables><zero>true</zero></systemPropertyVariables>")}
         |  ${execution("default-test", "test", "<systemPropertyVariables><tail>8</tail></systemPropertyVariables>")}
         |</executions></plugin>""".stripMargin
    )
    val (build, analyzer) = analyze(xml)
    val m = build.modules.head
    assertEquals(m.javaVersion, Some("21"))
    assertEquals(m.javacOptions, Seq("-Xlint"))
    assertEquals(m.testJvmOptions, Seq("-Dtail=8"))
    assertEquals(
      analyzer.warnings,
      Seq(
        "lib: skipped execution 'compile-java22' of maven-compiler-plugin: Deder runs only the default one",
        "lib: skipped execution 'zero-threads' of maven-surefire-plugin: Deder runs only the default one"
      )
    )
  }

  test("source and target are kept if the code uses packages that --release hides") {
    val dir = os.temp.dir()
    def imported(code: String, configuration: String) = {
      os.write.over(dir / "src/main/java/A.java", code, createFolders = true)
      val xml = withPlugins(
        project("lib", "", ""),
        s"<plugin><artifactId>maven-compiler-plugin</artifactId><configuration>$configuration</configuration></plugin>"
      ).replace(root.toString, dir.toString)
      val m = new MavenProjectAnalyzer(dir).analyze(EffectivePom.parse(projects(xml))).modules.head
      (m.javaVersion, m.javacOptions)
    }
    val sourceAndTarget =
      """<source>1.8</source><target>1.8</target>
        |<compilerArgs><arg>-J--add-exports=a/b=c</arg><arg>-sourcepath</arg><arg>x</arg><arg>-Xlint</arg></compilerArgs>""".stripMargin
    val unsafe = "class A { sun.misc.Unsafe unsafe; }"
    assertEquals(imported(unsafe, sourceAndTarget), (None, Seq("-Xlint", "-source", "8", "-target", "8")))
    assertEquals(imported("class A {}", sourceAndTarget), (Some("8"), Seq("-Xlint")))
    assertEquals(imported(unsafe, "<release>8</release>"), (Some("8"), Seq.empty))
  }

  test("executions that compile module-info.java are left to Deder") {
    val dir = os.temp.dir()
    os.write(dir / "src/main/java/module-info.java", "module lib {}", createFolders = true)
    def execution(id: String, configuration: String) =
      s"""<execution><id>$id</id><goals><goal>compile</goal></goals>
         |<configuration><release>9</release>$configuration</configuration></execution>""".stripMargin
    val sameSources = s"<compileSourceRoots><compileSourceRoot>$root/src/main/java</compileSourceRoot></compileSourceRoots>"
    val xml = withPlugins(
      project("lib", "", ""),
      s"""<plugin><artifactId>maven-compiler-plugin</artifactId><executions>
         |  <execution><id>default-compile</id><goals><goal>compile</goal></goals><configuration><release>8</release></configuration></execution>
         |  ${execution("included", "<includes><include>module-info.java</include></includes>")}
         |  ${execution("all", s"$sameSources<multiReleaseOutput>true</multiReleaseOutput>")}
         |  ${execution("other", "")}
         |</executions></plugin>""".stripMargin
    ).replace(root.toString, dir.toString)
    val analyzer = new MavenProjectAnalyzer(dir)
    val m = analyzer.analyze(EffectivePom.parse(projects(xml))).modules.head
    assertEquals(m.javaVersion, Some("8"))
    assertEquals(m.multiReleaseSources, Seq.empty)
    assertEquals(
      analyzer.warnings,
      Seq("lib: skipped execution 'other' of maven-compiler-plugin: Deder runs only the default one")
    )
  }

  test("multiReleaseSources are found when default-compile is disabled") {
    val dir = os.temp.dir()
    try {
      os.write(dir / "src/main/java11/module-info.java", "module lib {}", createFolders = true)
      os.write(dir / "src/main/java11/demo/A.java", "package demo; class A {}", createFolders = true)
      def execution(id: String, configuration: String) =
        s"""<execution><id>$id</id><phase>compile</phase><goals><goal>compile</goal></goals>
           |<configuration>$configuration</configuration></execution>""".stripMargin
      val xml = withPlugins(
        project("lib", "", ""),
        s"""<plugin><artifactId>maven-compiler-plugin</artifactId><executions>
           |  ${execution(
            "java11",
            s"""<release>11</release><multiReleaseOutput>true</multiReleaseOutput>
               |<compileSourceRoots><compileSourceRoot>$root/src/main/java11</compileSourceRoot></compileSourceRoots>
               |<compilerArgs><arg>-Xextra</arg></compilerArgs>""".stripMargin
          )}
           |  <execution><id>default-compile</id><phase>none</phase><goals><goal>compile</goal></goals></execution>
           |  ${execution("java8", "<release>8</release><compilerArgs><arg>-Xlint</arg></compilerArgs>")}
           |</executions></plugin>""".stripMargin
      ).replace(root.toString, dir.toString)
      val analyzer = new MavenProjectAnalyzer(dir)
      val m = analyzer.analyze(EffectivePom.parse(projects(xml))).modules.head
      assertEquals(m.javaVersion, Some("8"))
      assertEquals(m.javacOptions, Seq("-Xlint"))
      assertEquals(
        m.multiReleaseSources,
        Seq(MavenMultiReleaseSources("11", Seq("src/main/java11"), Seq("-Xextra")))
      )
      assertEquals(analyzer.warnings, Seq.empty)
    } finally os.remove.all(dir)
  }

  test("compiler executions with multiReleaseOutput become multiReleaseSources") {
    def execution(id: String, configuration: String) =
      s"<execution><id>$id</id><goals><goal>compile</goal></goals><configuration>$configuration</configuration></execution>"
    val common = "<arg>-Xlint</arg>"
    val xml = withPlugins(
      project("lib", "", "<properties><maven.compiler.release>21</maven.compiler.release></properties>"),
      s"""<plugin><artifactId>maven-compiler-plugin</artifactId><executions>
         |  ${execution(
          "compile-java22",
          s"""<release>22</release><multiReleaseOutput>true</multiReleaseOutput>
             |<compileSourceRoots><compileSourceRoot>$root/src/main/java22</compileSourceRoot></compileSourceRoots>
             |<compilerArgs>$common<arg>--add-modules</arg><arg>jdk.incubator.vector</arg></compilerArgs>""".stripMargin
        )}
         |  ${execution("default-compile", s"<compilerArgs>$common</compilerArgs>")}
         |</executions></plugin>""".stripMargin
    )
    val (build, analyzer) = analyze(xml)
    val m = build.modules.head
    assertEquals(m.javaVersion, Some("21"))
    assertEquals(m.javacOptions, Seq("-Xlint"))
    assertEquals(
      m.multiReleaseSources,
      Seq(MavenMultiReleaseSources("22", Seq("src/main/java22"), Seq("--add-modules", "jdk.incubator.vector")))
    )
    assertEquals(analyzer.warnings, Seq.empty)
    val pkl = MavenPklRenderer.render(build)
    val expected =
      """    multiReleaseSources {
        |      ["22"] {
        |        sources {
        |          "src/main/java22"
        |        }
        |        javacOptions {
        |          "--add-modules"
        |          "jdk.incubator.vector"
        |        }
        |      }
        |    }""".stripMargin
    assert(pkl.contains(expected), pkl)
  }

  test("formatDependency adds classifier, type and exclusions") {
    val dep = PomDependency(
      groupId = "org.foo",
      artifactId = "bar",
      version = Some("1.0"),
      scope = "compile",
      tpe = "zip",
      classifier = Some("dist"),
      systemPath = None,
      exclusions = Seq("org.x" -> "*")
    )
    assertEquals(
      MavenProjectAnalyzer.formatDependency(dep, None),
      Some("org.foo:bar:1.0,classifier=dist,type=zip,exclude=org.x%*")
    )
    assertEquals(
      MavenProjectAnalyzer.formatDependency(dep.copy(tpe = "test-jar", classifier = None, exclusions = Nil), None),
      Some("org.foo:bar:1.0,classifier=tests")
    )
  }

  test("uniqueVarNames makes valid, unique Pkl names") {
    assertEquals(
      MavenProjectAnalyzer.uniqueVarNames(Seq("my-lib.core", "my-lib-core", "module", "2fa", "x")),
      Seq("myLibCore", "myLibCore2", "moduleModule", "m2fa", "x")
    )
  }

  test("doImport runs the help plugin and reads the effective POM it writes") {
    val projectDir = os.temp.dir(prefix = "deder-maven-import-")
    try {
      val xml = noPlugins(project("lib", "", "")).replace(root.toString, projectDir.toString)
      var ranCmd = Seq.empty[String]
      val warnings = Seq.newBuilder[String]
      val logger = new ServerNotificationsLogger({
        case l: ServerNotification.Log if l.level == ServerNotification.LogLevel.WARNING => warnings += l.message
        case _                                                                          => ()
      })
      val importer = new MavenImporter(
        logger,
        (cmd, cwd) => {
          ranCmd = cmd
          assertEquals(cwd, projectDir)
          val out = cmd.collectFirst { case s"-Doutput=$path" => os.Path(path) }.get
          os.write.over(out, xml)
          0
        }
      )
      val pkl = ProjectContext.run(ProjectContext(projectDir))(importer.doImport())
      assertEquals(ranCmd.head, if scala.util.Properties.isWin then "mvn.cmd" else "mvn")
      assert(ranCmd.exists(_.endsWith(s":maven-help-plugin:${MavenImporter.HelpPluginVersion}:effective-pom")), ranCmd)
      assert(pkl.contains("""id = "lib""""), pkl)
      assertEquals(warnings.result(), Seq.empty)
    } finally os.remove.all(projectDir)
  }

  private val providedLombokAndServlet =
    """<dependencies>
      |  <dependency><groupId>org.projectlombok</groupId><artifactId>lombok</artifactId><version>1.18.42</version><scope>provided</scope></dependency>
      |  <dependency><groupId>jakarta.servlet</groupId><artifactId>jakarta.servlet-api</artifactId><version>6.0.0</version><scope>provided</scope></dependency>
      |  <dependency><groupId>org.openjdk.jmh</groupId><artifactId>jmh-generator-annprocess</artifactId><version>1.37</version><scope>test</scope></dependency>
      |</dependencies>""".stripMargin

  test("processors on the classpath become javacAnnotationProcessorDeps, provided dependencies are visible to tests") {
    val (build, _) = analyze(noPlugins(project("lib", "", providedLombokAndServlet)))
    val m = build.modules.head
    val (lombok, servlet) = ("org.projectlombok:lombok:1.18.42", "jakarta.servlet:jakarta.servlet-api:6.0.0")
    val jmh = "org.openjdk.jmh:jmh-generator-annprocess:1.37"
    assertEquals(m.compileOnlyDeps, Seq(lombok, servlet))
    assertEquals(m.annotationProcessorDeps, Seq(lombok))
    assertEquals(m.testDeps, Seq(servlet, jmh))
    assertEquals(m.testAnnotationProcessorDeps, Seq(jmh))
  }

  test("annotationProcessorPaths that are modules of the build become javacAnnotationProcessorModuleDeps") {
    val app = withPlugins(
      project("app", "app", ""),
      """<plugin><artifactId>maven-compiler-plugin</artifactId><configuration><annotationProcessorPaths>
        |  <path><groupId>com.example</groupId><artifactId>checks</artifactId><version>1.0.0</version></path>
        |  <path><groupId>org.mapstruct</groupId><artifactId>mapstruct-processor</artifactId><version>1.6.3</version></path>
        |</annotationProcessorPaths></configuration></plugin>""".stripMargin
    )
    val (build, _) = analyze(projects(noPlugins(project("checks", "checks", "")), app))
    val m = build.modules.find(_.id == "app").get
    assertEquals(m.annotationProcessorModuleDeps, Seq("checks.main"))
    assertEquals(m.annotationProcessorDeps, Seq("org.mapstruct:mapstruct-processor:1.6.3"))
    val pkl = MavenPklRenderer.render(build)
    assert(pkl.contains("    javacAnnotationProcessorModuleDeps {\n      checks.main\n    }"), pkl)
  }

  test("configuration of testCompile is only for the test module, which can use its own main module as a processor") {
    def path(groupId: String, artifactId: String) =
      s"<path><groupId>$groupId</groupId><artifactId>$artifactId</artifactId><version>1.0.0</version></path>"
    val xml = withPlugins(
      project("lib", "", ""),
      s"""<plugin><artifactId>maven-compiler-plugin</artifactId>
         |  <configuration><annotationProcessorPaths>${path("x", "service")}</annotationProcessorPaths></configuration>
         |  <executions>
         |    <execution><id>default-testCompile</id><goals><goal>testCompile</goal></goals><configuration>
         |      <compilerArgs><arg>-parameters</arg></compilerArgs>
         |      <annotationProcessorPaths>${path("com.example", "lib")}${path("x", "service")}${path("x", "other")}</annotationProcessorPaths>
         |    </configuration></execution>
         |    <execution><id>default-compile</id><goals><goal>compile</goal></goals><configuration>
         |      <annotationProcessorPaths>${path("x", "service")}</annotationProcessorPaths>
         |    </configuration></execution>
         |  </executions>
         |</plugin>""".stripMargin
    )
    val m = analyze(xml)._1.modules.head
    assertEquals(m.annotationProcessorModuleDeps, Seq.empty)
    assertEquals(m.annotationProcessorDeps, Seq("x:service:1.0.0"))
    assertEquals(m.javacOptions, Seq.empty)
    assertEquals(m.testAnnotationProcessorModuleDeps, Seq(s"${m.varName}.main"))
    assertEquals(m.testAnnotationProcessorDeps, Seq("x:other:1.0.0"))
    assertEquals(m.testJavacOptions, Seq("-parameters"))
  }

  test("source directories can be outside of the module, but not of the project") {
    def sources(dir: String) = {
      val xml = noPlugins(project("lib", "modules/lib", ""))
      val projects = EffectivePom.parse(xml).map(_.copy(sourceDirectory = Some(dir)))
      new MavenProjectAnalyzer(root).analyze(projects).modules.head.extraSources
    }
    assertEquals(sources((root / "modules/shared/java").toString), Seq("../shared/java"))
    assertEquals(sources((root / "modules/lib/java").toString), Seq("java"))
    assertEquals(sources((root / "modules").toString), Seq.empty)
    assertEquals(sources((root / os.up / "other").toString), Seq.empty)
  }

  test("annotationProcessorPaths replace the processors on the classpath") {
    val xml = withPlugins(
      project("lib", "", providedLombokAndServlet),
      """<plugin><artifactId>maven-compiler-plugin</artifactId><configuration><annotationProcessorPaths>
        |  <path><groupId>org.mapstruct</groupId><artifactId>mapstruct-processor</artifactId><version>1.6.3</version></path>
        |</annotationProcessorPaths></configuration></plugin>""".stripMargin
    )
    val m = analyze(xml)._1.modules.head
    assertEquals(m.annotationProcessorDeps, Seq("org.mapstruct:mapstruct-processor:1.6.3"))
    assertEquals(m.testAnnotationProcessorDeps, Seq.empty)
  }

  test("tests can have another Java version, and source filters are reported") {
    val xml = withPlugins(
      project("lib", "", ""),
      """<plugin><artifactId>maven-compiler-plugin</artifactId>
        |  <configuration><testExcludes><testExclude>**/*Benchmark*</testExclude><exclude>**/testdata/**</exclude></testExcludes></configuration>
        |  <executions>
        |    <execution><goals><goal>testCompile</goal></goals><configuration><release>11</release></configuration></execution>
        |    <execution><goals><goal>compile</goal></goals><configuration>
        |      <release>8</release><excludes><exclude>**/package-info.java</exclude></excludes>
        |    </configuration></execution>
        |  </executions>
        |</plugin>""".stripMargin
    )
    val (build, analyzer) = analyze(xml)
    assertEquals(build.modules.head.javaVersion, Some("8"))
    assertEquals(build.modules.head.testJavaVersion, Some("11"))
    assertEquals(
      analyzer.warnings,
      Seq(
        "lib: ignored testExcludes of maven-compiler-plugin (**/*Benchmark*, **/testdata/**): " +
          "Deder compiles all files in the source directories"
      )
    )
  }
}
