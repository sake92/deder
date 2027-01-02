package ba.sake.deder.importing.sbt

import ba.sake.deder.core.ServerNotificationsLogger
import ba.sake.tupson.parseJson
import munit.FunSuite

class SbtImporterSuite extends FunSuite {

  private val noopLogger = ba.sake.deder.core.ServerNotificationsLogger(_ => ())

  private def projectExportJson(id: String, base: String, scalaVersion: String): String =
    s"""{
       |  "id": "$id",
       |  "base": "$base",
       |  "name": "$id",
       |  "scalaVersion": "$scalaVersion",
       |  "configurations": [
       |    { "name": "compile", "sourceDirs": ["src/main/scala"] },
       |    { "name": "test", "extends": ["runtime", "compile"], "isTest": true, "sourceDirs": ["src/test/scala"] }
       |  ],
       |  "interProjectDependencies": [],
       |  "externalDependencies": [],
       |  "repositories": [],
       |  "plugins": [],
       |  "organization": "com.example",
       |  "artifactName": "$id",
       |  "artifactType": "jar",
       |  "artifactClassifier": null,
       |  "version": "0.1.0",
       |  "description": "",
       |  "homepage": null,
       |  "developers": [],
       |  "licenses": [],
       |  "scmInfo": null
       |}""".stripMargin

  private def withExportedBuildFiles(files: Seq[(String, String)])(body: => Unit): Unit = {
    val exportDir = os.pwd / "target/build-export"
    val backupDir = os.pwd / "target/build-export-sbt-importer-suite-backup"
    if os.exists(backupDir) then os.remove.all(backupDir)
    if os.exists(exportDir) then os.move(exportDir, backupDir)
    os.makeDir.all(exportDir)
    files.foreach { case (fileName, content) =>
      os.write.over(exportDir / fileName, content)
    }
    try body
    finally {
      if os.exists(exportDir) then os.remove.all(exportDir)
      if os.exists(backupDir) then os.move(backupDir, exportDir)
    }
  }

  private def withExportBuildPluginPath(body: => Unit): Unit = {
    val projectDir = os.pwd / "project"
    os.makeDir.all(projectDir)
    val pluginPath = projectDir / "exportBuildStructure.sbt"
    val backupPath = projectDir / "exportBuildStructure-sbt-importer-suite-backup.sbt"
    if os.exists(backupPath) then os.remove(backupPath)
    if os.exists(pluginPath) then os.move(pluginPath, backupPath)
    try body
    finally {
      if os.exists(pluginPath) then os.remove(pluginPath)
      if os.exists(backupPath) then os.move(backupPath, pluginPath)
    }
  }

  private def readAndParseExportedModules(importer: SbtImporter): IndexedSeq[ExportedProjectExportFile] = {
    val method = classOf[SbtImporter].getDeclaredMethods.find(_.getName == "readAndParseExportedModules").get
    method.setAccessible(true)
    method.invoke(importer).asInstanceOf[IndexedSeq[ExportedProjectExportFile]]
  }

  private def dumpSbtBuild(importer: SbtImporter): Unit = {
    val method = classOf[SbtImporter].getDeclaredMethods.find(_.getName == "dumpSbtBuild").get
    method.setAccessible(true)
    method.invoke(importer)
  }

  test("parses concrete exported file metadata from filename") {
    val metadata = ExportedProjectExportFile.parseFileName("myproject_3.3.4.json")

    assertEquals(metadata.projectId, "myproject")
    assertEquals(metadata.scalaVersion, "3.3.4")
  }

  test("parses 0.0.5 exported project file without crossScalaVersions in payload") {
    val exportedFile = ExportedProjectExportFile.parse(
      os.pwd / "target/build-export/myproject_3.3.4.json",
      """{
        |  "id": "myproject",
        |  "base": "/workspace/myproject",
        |  "name": "myproject",
        |  "scalaVersion": "3.3.4",
        |  "configurations": [
        |    { "name": "compile", "javacOptions": ["-Xlint:unchecked"], "scalacOptions": ["-deprecation"],
        |      "sourceDirs": ["src/main/scala"], "resourceDirs": ["src/main/resources"] },
        |    { "name": "test", "extends": ["runtime", "compile"], "isTest": true,
        |      "sourceDirs": ["src/test/scala"], "resourceDirs": ["src/test/resources"] }
        |  ],
        |  "interProjectDependencies": [],
        |  "externalDependencies": [],
        |  "repositories": ["https://repo1.maven.org/maven2"],
        |  "plugins": [],
        |  "organization": "com.example",
        |  "artifactName": "myproject",
        |  "artifactType": "jar",
        |  "artifactClassifier": null,
        |  "version": "0.1.0",
        |  "description": "demo",
        |  "homepage": null,
        |  "developers": [],
        |  "licenses": [],
        |  "scmInfo": null
        |}""".stripMargin
    )

    assertEquals(exportedFile.exportedProjectId, "myproject")
    assertEquals(exportedFile.exportedScalaVersion, "3.3.4")
    assertEquals(exportedFile.platform, ExportedPlatform.Jvm)
    assertEquals(exportedFile.payload.id, "myproject")
    assertEquals(exportedFile.payload.scalaVersion, "3.3.4")
    assertEquals(exportedFile.main.scalacOptions, Seq("-deprecation"))
    assertEquals(exportedFile.main.sourceDirs, Seq("src/main/scala"))
    assertEquals(exportedFile.test.`extends`, Seq("runtime", "compile"))
    assertEquals(exportedFile.test.sourceDirs, Seq("src/test/scala"))
  }

  test("rejects exported filename metadata that disagrees with payload metadata") {
    val ex = intercept[IllegalArgumentException] {
      ExportedProjectExportFile.parse(
        os.pwd / "target/build-export/app_2.13.15.json",
        projectExportJson("different-app", os.pwd.toString, "3.3.5")
      )
    }

    assert(clue(ex.getMessage).contains("does not match"))
  }

  test("keeps multiple concrete root-level exports") {
    withExportedBuildFiles(Seq(
      "app_2.13.15.json" -> projectExportJson("app", os.pwd.toString, "2.13.15"),
      "app_3.3.5.json" -> projectExportJson("app", os.pwd.toString, "3.3.5"),
    )) {
      val importer = new SbtImporter(noopLogger)
      val exports = readAndParseExportedModules(importer)

      assertEquals(exports.map(_.exportedScalaVersion), IndexedSeq("2.13.15", "3.3.5"))
      assert(exports.forall(_.base == os.pwd.toString))
    }
  }

  test("fails with a clear error when sbt export exits non-zero") {
    withExportBuildPluginPath {
      val importer = new SbtImporter(noopLogger, _ => 23)

      val ex = intercept[java.lang.reflect.InvocationTargetException] {
        dumpSbtBuild(importer)
      }.getCause

      assert(clue(ex).isInstanceOf[IllegalStateException])
      assert(clue(ex.getMessage).contains("exportAllBuildStructures"))
      assert(clue(ex.getMessage).contains("23"))
    }
  }

  test("clears stale build-export files before running sbt export") {
    withExportedBuildFiles(Seq(
      "app_3.3.5.json" -> projectExportJson("app", os.pwd.toString, "3.3.5")
    )) {
      withExportBuildPluginPath {
        val exportDir = os.pwd / "target/build-export"
        val importer = new SbtImporter(noopLogger, _ => {
          assert(os.exists(exportDir))
          assertEquals(os.list(exportDir).toIndexedSeq, IndexedSeq.empty)
          17
        })

        intercept[java.lang.reflect.InvocationTargetException] {
          dumpSbtBuild(importer)
        }

        assert(os.exists(exportDir))
        assertEquals(os.list(exportDir).toIndexedSeq, IndexedSeq.empty)
      }
    }
  }

  test("isPluginDependency returns true for 'plugin' configuration") {
    val dep = DependencyExport(
      organization = "org.wartremover",
      name = "wartremover_3",
      revision = "3.5.0",
      extraAttributes = Map.empty,
      configurations = Some("plugin"),
      excludes = Seq.empty,
      crossVersion = "full"
    )
    assert(SbtProjectAnalyzer.isPluginDependency(dep))
  }

  test("isPluginDependency returns true for 'plugin->default' configuration") {
    val dep = DependencyExport(
      organization = "org.wartremover",
      name = "wartremover_3",
      revision = "3.5.0",
      extraAttributes = Map.empty,
      configurations = Some("plugin->default(compile)"),
      excludes = Seq.empty,
      crossVersion = "full"
    )
    assert(SbtProjectAnalyzer.isPluginDependency(dep))
  }

  test("isPluginDependency returns false for 'test' configuration") {
    val dep = DependencyExport(
      organization = "org.scalameta",
      name = "munit_3",
      revision = "1.2.1",
      extraAttributes = Map.empty,
      configurations = Some("test"),
      excludes = Seq.empty,
      crossVersion = "binary"
    )
    assert(!SbtProjectAnalyzer.isPluginDependency(dep))
  }

  test("isPluginDependency returns false for None configuration") {
    val dep = DependencyExport(
      organization = "org.jsoup",
      name = "jsoup",
      revision = "1.21.1",
      extraAttributes = Map.empty,
      configurations = None,
      excludes = Seq.empty,
      crossVersion = "none"
    )
    assert(!SbtProjectAnalyzer.isPluginDependency(dep))
  }

  test("formatDependency produces correct Maven coordinate for full crossVersion") {
    val dep = DependencyExport(
      organization = "org.wartremover",
      name = "wartremover",
      revision = "3.5.0",
      extraAttributes = Map.empty,
      configurations = Some("plugin"),
      excludes = Seq.empty,
      crossVersion = "full"
    )
    assertEquals(SbtProjectAnalyzer.formatDependency(dep, "3.3.5"), "org.wartremover:::wartremover:3.5.0")
  }

  test("formatDependency produces correct Maven coordinate for binary crossVersion") {
    val dep = DependencyExport(
      organization = "org.scalameta",
      name = "munit",
      revision = "1.2.1",
      extraAttributes = Map.empty,
      configurations = None,
      excludes = Seq.empty,
      crossVersion = "binary"
    )
    assertEquals(SbtProjectAnalyzer.formatDependency(dep, "3.3.5"), "org.scalameta::munit:1.2.1")
  }

  test("formatDependency produces correct Maven coordinate for Java dependency") {
    val dep = DependencyExport(
      organization = "org.jsoup",
      name = "jsoup",
      revision = "1.21.1",
      extraAttributes = Map.empty,
      configurations = None,
      excludes = Seq.empty,
      crossVersion = "none"
    )
    assertEquals(SbtProjectAnalyzer.formatDependency(dep, "3.3.5"), "org.jsoup:jsoup:1.21.1")
  }

  test("dependencies are correctly partitioned between deps and scalacPluginDeps") {
    val regularDep = DependencyExport(
      organization = "org.jsoup",
      name = "jsoup",
      revision = "1.21.1",
      extraAttributes = Map.empty,
      configurations = None,
      excludes = Seq.empty,
      crossVersion = "none"
    )
    val pluginDep = DependencyExport(
      organization = "org.wartremover",
      name = "wartremover",
      revision = "3.5.0",
      extraAttributes = Map.empty,
      configurations = Some("plugin"),
      excludes = Seq.empty,
      crossVersion = "full"
    )
    val testDep = DependencyExport(
      organization = "org.scalameta",
      name = "munit",
      revision = "1.2.1",
      extraAttributes = Map.empty,
      configurations = Some("test"),
      excludes = Seq.empty,
      crossVersion = "binary"
    )

    val allDeps = Seq(regularDep, pluginDep, testDep)
    val (plugins, regular) = allDeps.partition(SbtProjectAnalyzer.isPluginDependency)

    assertEquals(plugins.length, 1)
    assertEquals(plugins.head.name, "wartremover")
    assertEquals(regular.length, 2)
    assert(regular.exists(_.name == "jsoup"))
    assert(regular.exists(_.name == "munit"))
  }

  test("sbt 2 runs without a background server") {
    val root = os.temp.dir()
    def args(sbtVersion: String) = {
      os.write.over(root / "project/build.properties", s"# comment\nsbt.version = $sbtVersion\n", createFolders = true)
      SbtImporter.sbtExportCommand(root).tail
    }
    assertEquals(args("1.13.2"), Seq("exportAllBuildStructures"))
    assertEquals(args("2.0.12"), Seq("--server", "exportAllBuildStructures"))
  }

  test("sets the sbt version only when the build has none") {
    val root = os.temp.dir()
    val buildProperties = root / "project/build.properties"
    SbtImporter.ensureSbtVersion(root)
    assert(clue(os.read(buildProperties)).startsWith("sbt.version=1."))
    os.write.over(buildProperties, "sbt.version=1.9.0")
    SbtImporter.ensureSbtVersion(root)
    assertEquals(os.read(buildProperties), "sbt.version=1.9.0")
    os.write.over(buildProperties, "other=1")
    SbtImporter.ensureSbtVersion(root)
    assert(clue(os.read(buildProperties)).startsWith("other=1\nsbt.version=1."))
  }

  test("warns about settings that can't be imported") {
    val root = os.temp.dir()
    def warning(hasMainClass: Boolean = false) = SbtImporter.unmappedSettingsWarning(root, hasMainClass)
    os.write(root / "build.sbt", "// assembly / mainClass := None\nCompile / mainClass := Some(\"x.Main\")\n")
    // sbt 2 makes this directory
    os.makeDir(root / ".sbt")
    assertEquals(warning(), None)
    os.write(root / "project/Build.scala", "assembly / mainClass := Some(\"x.Main\")\n", createFolders = true)
    assert(clue(warning()).exists(_.contains("sets `assembly / mainClass`, which")))
    assertEquals(warning(hasMainClass = true), None)
    os.write.append(root / "build.sbt", "nativeConfig ~= { _.withMultithreading(true) }\n")
    assertEquals(warning(hasMainClass = true), None)
    os.write.append(root / "build.sbt", "nativeConfig ~= {\n  _.withLinkingOptions(Seq(\"-lz\"))\n}\n")
    assert(clue(warning()).exists(_.contains("`mainClass` and `nativeLinkingOptions`")))
  }

  test("warns about arguments of test frameworks") {
    def project(id: String, arguments: TestArgumentsExport*) = {
      val p = projectExportJson(id, os.pwd.toString, "3.3.4").parseJson[ProjectExport]
      p.copy(configurations = p.configurations.map(c => if c.isTest then c.copy(testArguments = arguments) else c))
    }
    val excludeSlow = TestArgumentsExport(Seq("munit.Framework"), Seq("--exclude-tags=Slow"))
    assertEquals(SbtImporter.testArgumentsWarning(Seq(project("a"))), None)
    val warning = SbtImporter.testArgumentsWarning(
      Seq(project("b", excludeSlow), project("a", excludeSlow), project("c", TestArgumentsExport(Seq.empty, Seq("-v", "-a")))))
    assert(clue(warning).exists(_.contains("`--exclude-tags=Slow` (a, b) and `-v -a` (c)")))
  }

  test("warns about configurations that can't be imported") {
    val root = os.temp.dir()
    os.write(root / "app/src/multi-jvm/scala/M.scala", "object M", createFolders = true)
    def configuration(name: String, parents: String*) =
      ConfigurationExport(name, `extends` = parents, sourceDirs = Seq((root / "app/src" / name / "scala").toString))
    val app = projectExportJson("app", (root / "app").toString, "3.3.4").parseJson[ProjectExport]
    val project = app.copy(configurations = app.configurations ++ Seq(
      configuration("it", "runtime", "compile"), configuration("multi-jvm", "test", "runtime", "compile"),
      configuration("off", "test").copy(skip = true)))
    assertEquals(project.extraConfigurations.map(_.name), Seq("it"))
    // cross-built projects have the same directory more than once
    assertEquals(SbtImporter.unsupportedConfigurationWarnings(root, Seq(project, project)), Seq(
      "The sbt configuration `multi-jvm` can't be imported, so `app/src/multi-jvm/scala` isn't in the build. " +
        "Add a module for it in deder.pkl yourself."))
  }

  test("warns about filters of source files, not of others") {
    def warning(line: String) = {
      val root = os.temp.dir()
      os.write(root / "build.sbt", line)
      SbtImporter.sourceFiltersWarning(root)
    }
    assert(clue(warning("Test / unmanagedSources / excludeFilter := HiddenFileFilter")).exists(_.contains("sets `excludeFilter` for")))
    assert(clue(warning("includeFilter in (Compile, unmanagedSources) := \"*.scala\"")).exists(_.contains("`includeFilter`")))
    assert(clue(warning("Compile / unmanagedSources := {")).exists(_.contains("sets `unmanagedSources` for")))
    assert(clue(warning("Test / sources ~= (_.filterNot(_.name == \"A.scala\"))")).exists(_.contains("sets `sources` for")))
    assertEquals(warning("Compile / doc / sources := Nil"), None)
    assertEquals(warning("Compile / unmanagedSourceDirectories := Nil"), None)
    assertEquals(warning("Compile / PB.generate / excludeFilter := \"a.proto\""), None)
    assertEquals(warning("Compile / unmanagedResources / excludeFilter := \"a.txt\""), None)
  }

  test("a command that waits for input doesn't hang") {
    assume(!scala.util.Properties.isWin, "needs `cat`")
    val exitCode = SbtImporter.runLogged(ServerNotificationsLogger(_ => ()), Seq("cat"))
    assertEquals(exitCode, 0)
  }
}
