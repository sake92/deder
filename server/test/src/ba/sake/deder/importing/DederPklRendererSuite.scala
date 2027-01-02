package ba.sake.deder.importing

import munit.FunSuite
import ba.sake.deder.importing.common.{
  PublishInfo,
  ModuleDef,
  ModuleDepRef,
  ScmDef,
  ConcreteModule,
  TemplateOptionsReader,
  LicenseDef,
  DederBuild,
  RepositoryDef,
  DeveloperDef,
  DepDef,
  PlatformProperty,
  ModuleGroup,
  DederPklRenderer
}
import ba.sake.deder.config.DederProject
import ba.sake.deder.config.DederProject.*
import ba.sake.deder.config.{ConfigParser, LocalConfigPackage}
import scala.jdk.CollectionConverters.*

class DederPklRendererSuite extends FunSuite {

  // ---- structural helpers ----

  /** The PklProject the importer writes, with the Deder config package as a local dependency. */
  private def localConfigPklProject(configPklProject: os.Path): String =
    DederPklRenderer
      .pklProject("0.0.0")
      .replaceFirst(
        """\{ uri = "package://sake92\.github\.io/deder/pkl/config@[^"]+" \}""",
        s"""= import("${configPklProject.toNIO.toUri}")"""
      )

  /** Renders and evaluates Pkl, returning DederProject. Resolves schema from local files. */
  private def evaluateRender(build: DederBuild): DederProject = {
    val pklText = DederPklRenderer.render(build)
    val configPklProject = LocalConfigPackage.pklProject
    val tmpDir = LocalConfigPackage.tempProjectDir()
    try {
      val pklFile = tmpDir / "deder.pkl"
      os.write(pklFile, pklText)
      os.write(tmpDir / "PklProject", localConfigPklProject(configPklProject))
      val result = new ConfigParser(writeJson = false).parse(pklFile)
      result match {
        case Right(project) => project
        case Left(err)      => fail(s"Rendered Pkl is invalid:\n$err\n\nOutput:\n$pklText")
      }
    } finally {
      try { os.remove.all(tmpDir) } catch { case _: Exception => () }
    }
  }

  private def renderedModules(build: DederBuild): Seq[DederModule] =
    evaluateRender(build).modules.asScala.toSeq

  private def renderedModuleIds(build: DederBuild): Seq[String] =
    renderedModules(build).map(_.id)

  private def findBy(suffix: String, mods: Seq[DederModule]): DederModule =
    mods.find(_.id.endsWith(suffix)).getOrElse(fail(s"No module ending with '$suffix' in ${mods.map(_.id)}"))

  private def findModule(id: String, mods: Seq[DederModule]): DederModule =
    mods.find(_.id == id).getOrElse(fail(s"No module with id '$id' in ${mods.map(_.id)}"))

  private def scalaMod(mod: DederModule): ScalaModule =
    mod.asInstanceOf[ScalaModule]

  // ---- data builders ----

  private def emptyModule(
      scalaVersion: String = "3.3.5",
      scalacOptions: Seq[String] = Seq.empty,
      javacOptions: Seq[String] = Seq.empty,
      deps: Seq[DepDef] = Seq.empty,
      scalacPluginDeps: Seq[DepDef] = Seq.empty,
      testDeps: Seq[DepDef] = Seq.empty,
      moduleDeps: Seq[ModuleDepRef] = Seq.empty,
      testModuleDeps: Seq[ModuleDepRef] = Seq.empty,
      publish: Option[PublishInfo] = None,
      scalaJsVersion: Option[String] = None,
      scalaNativeVersion: Option[String] = None
  ): ModuleDef = ModuleDef(
    scalaVersion = scalaVersion,
    scalacOptions = scalacOptions,
    javacOptions = javacOptions,
    deps = deps,
    scalacPluginDeps = scalacPluginDeps,
    testDeps = testDeps,
    moduleDeps = moduleDeps,
    testModuleDeps = testModuleDeps,
    scalaJsVersion = scalaJsVersion,
    scalaNativeVersion = scalaNativeVersion,
    publish = publish,
    sources = Seq.empty,
    testSources = Seq.empty,
    resources = Seq.empty,
    testResources = Seq.empty
  )

  private def singleModuleBuild(
      name: String = "myapp",
      jvmMod: ModuleDef = emptyModule(),
      jsMod: Option[ModuleDef] = None,
      nativeMod: Option[ModuleDef] = None,
      layout: DederProject.DirLayout = DederProject.DirLayout.SBT,
      crossScalaVersions: Seq[String] = Seq.empty
  ): DederBuild = DederBuild(
    moduleGroups = Seq(
      ModuleGroup(
        builderVarName = name,
        root = ".",
        layout = layout,
        crossScalaVersions = crossScalaVersions,
        jvmModule = jvmMod,
        jsModule = jsMod,
        nativeModule = nativeMod,
        hasJsModule = jsMod.isDefined,
        hasNativeModule = nativeMod.isDefined,
        usesTpolecat = false,
        usesTypelevel = false
      )
    ),
    repositories = Seq.empty
  )

  private def concreteCrossGroup(
      name: String,
      versions: Seq[String],
      slices: Seq[(String, String, ModuleDef)],
      layout: DederProject.DirLayout = DederProject.DirLayout.SBT,
      root: String = "."
  ): ModuleGroup =
    ModuleGroup(
      builderVarName = name,
      root = root,
      layout = layout,
      crossScalaVersions = versions,
      concreteModules = slices.map { (scalaVersion, platform, module) =>
        ConcreteModule(
          sbtProjectId = name,
          scalaVersion = scalaVersion,
          platform = platform,
          module = module
        )
      }
    )

  private def dep(
      org: String,
      name: String,
      version: String,
      crossVersion: String = "none",
      platform: Option[String] = None
  ): DepDef = {
    val scalaColon = crossVersion match {
      case "full"   => ":::"
      case "binary" => "::"
      case _        => ":"
    }
    val platformColon = platform match {
      case Some(_) => "::"
      case None    => ":"
    }
    DepDef(
      formatted = s"$org$scalaColon$name$platformColon$version",
      organization = org,
      name = name
    )
  }

  // ---- module structure tests ----

  test("single Scala module has correct structure") {
    val build = singleModuleBuild(name = "myapp")
    val mods = renderedModules(build)
    assertEquals(mods.length, 2)
    assert(mods.exists(_.id == "myapp"), s"ids: ${mods.map(_.id)}")
    assert(mods.exists(_.id == "myapp-test"))
    // main is SCALA, test is SCALA_TEST
    val main = findModule("myapp", mods)
    val test = findModule("myapp-test", mods)
    assertEquals(main.`type`, ModuleType.SCALA)
    assertEquals(test.`type`, ModuleType.SCALA_TEST)
  }

  test("cross-platform with JS and native has correct module count and IDs") {
    val jvmMod = emptyModule(scalaVersion = "3.3.5")
    val jsMod = emptyModule(scalaVersion = "3.3.5", scalaJsVersion = Some("1.18.2"))
    val nativeMod = emptyModule(scalaVersion = "3.3.5", scalaNativeVersion = Some("0.5.10"))
    val build = DederBuild(
      moduleGroups = Seq(
        ModuleGroup("core", ".", DederProject.DirLayout.SBT_CROSS_FULL, Seq.empty,
          jvmMod, Some(jsMod), Some(nativeMod), true, true, false, false)
      ),
      repositories = Seq.empty
    )
    val ids = renderedModuleIds(build)
    assertEquals(ids.length, 6)
    assert(ids.contains("core-jvm-3.3.5"))
    assert(ids.contains("core-jvm-test-3.3.5"))
    assert(ids.contains("core-js-3.3.5"))
    assert(ids.contains("core-js-test-3.3.5"))
    assert(ids.contains("core-native-3.3.5"))
    assert(ids.contains("core-native-test-3.3.5"))
  }

  test("sanitizes module names into valid Pkl identifiers and version-last IDs") {
    val mod = emptyModule(scalaVersion = "2.13.18")
    val build = DederBuild(
      moduleGroups = Seq(
        ModuleGroup("my_lib_ext", ".", DederProject.DirLayout.SBT, Seq.empty,
          mod, None, None, false, false, false, false)
      ),
      repositories = Seq.empty
    )
    val ids = renderedModuleIds(build)
    assert(ids.contains("my_lib_ext"))
    assert(ids.contains("my_lib_ext-test"))
  }

  // ---- scalacOptions / javacOptions ----

  test("scalacOptions are present on rendered module") {
    val mod = emptyModule(scalacOptions = Seq("-deprecation", "-Xfatal-warnings"))
    val build = singleModuleBuild(jvmMod = mod)
    val m = scalaMod(findModule("myapp", renderedModules(build)))
    assertEquals(m.scalacOptions.asScala.toSeq, Seq("-deprecation", "-Xfatal-warnings"))
  }

  test("dependencies of some Scala versions stay before the common ones") {
    val junit = dep("junit", "junit", "4.13.2")
    def jsModule(scalaVersion: String, testDeps: DepDef*) =
      (scalaVersion, "js", emptyModule(scalaVersion = scalaVersion, testDeps = testDeps, scalaJsVersion = Some("1.22.0")))
    val group = concreteCrossGroup(
      "lib",
      Seq("2.13.18", "3.3.9"),
      Seq(
        jsModule("2.13.18", dep("com.example", "js-junit", "1.0.0", "binary"), junit, dep("com.example", "only213", "1.0.0")),
        jsModule("3.3.9", dep("com.example", "js-junit_2.13", "1.0.0"), junit)
      )
    )
    val modules = renderedModules(DederBuild(moduleGroups = Seq(group), repositories = Seq.empty))
    def testDeps(scalaVersion: String) =
      scalaMod(modules.find(m => m.id.contains("test") && m.id.contains(scalaVersion)).get).deps.asScala.toSeq
    assertEquals(
      testDeps("2.13.18"),
      Seq("com.example::js-junit:1.0.0", "junit:junit:4.13.2", "com.example:only213:1.0.0")
    )
    assertEquals(testDeps("3.3.9"), Seq("com.example:js-junit_2.13:1.0.0", "junit:junit:4.13.2"))
  }

  test("test modules have their own options only when they differ from main") {
    val mod = emptyModule(scalacOptions = Seq("-Werror", "-Xlint"), javacOptions = Seq("-parameters"))
    def testOptions(m: ModuleDef) = {
      val test = scalaMod(findModule("myapp-test", renderedModules(singleModuleBuild(jvmMod = m))))
      (test.scalacOptions.asScala.toSeq, test.javacOptions.asScala.toSeq)
    }
    assertEquals(testOptions(mod), (Seq("-Werror", "-Xlint"), Seq("-parameters")))
    val differentMod = mod.copy(testScalacOptions = Some(Seq("-Werror")), testJavacOptions = Some(Seq("-parameters", "-g")))
    assertEquals(testOptions(differentMod), (Seq("-Werror"), Seq("-parameters", "-g")))
  }

  test("Scala.js and Scala Native properties are rendered when they aren't the default, also for tests") {
    val js = emptyModule(scalaJsVersion = Some("1.22.0"))
      .copy(platformProperties = Seq(PlatformProperty("moduleKind", "\"es-module\"", "\"no-module\"")))
    val native = emptyModule(scalaNativeVersion = Some("0.5.12")).copy(platformProperties =
      Seq(PlatformProperty("multithreading", "true", "null"), PlatformProperty("gc", "\"immix\"", "\"immix\""))
    )
    val build = singleModuleBuild(jsMod = Some(js), nativeMod = Some(native))
    assert(!clue(DederPklRenderer.render(build)).contains("gc ="))
    val modules = renderedModules(build)
    val jsKinds = modules.collect { case m: ScalaJsModule => m.moduleKind.toString; case m: ScalaJsTestModule => m.moduleKind.toString }
    assertEquals(jsKinds, Seq("es-module", "es-module"))
    val nativeThreads = modules.collect { case m: ScalaNativeModule => m.multithreading; case m: ScalaNativeTestModule => m.multithreading }
    assertEquals(nativeThreads.map(_.booleanValue), Seq(true, true))
  }

  test("semanticdbEnabled is only rendered when the build enables it") {
    val mod = emptyModule()
    assert(!DederPklRenderer.render(singleModuleBuild(jvmMod = mod)).contains("semanticdbEnabled"))
    val build = singleModuleBuild(jvmMod = mod.copy(semanticdbEnabled = true))
    assert(DederPklRenderer.render(build).contains("semanticdbEnabled = true"))
    assert(renderedModules(build).forall(m => scalaMod(m).semanticdbEnabled))
  }

  test("pipelining is rendered once in the shared template, if all of its modules have it") {
    val options = Seq("-deprecation", "-feature", "-unchecked", "-Wunused:all", "-Xfatal-warnings", "-Wvalue-discard")
    def rendered(pipelining: Boolean*) = {
      val groups = pipelining.zipWithIndex.map { (isPipelined, i) =>
        singleModuleBuild(s"m$i", emptyModule(scalacOptions = options).copy(pipelining = isPipelined)).moduleGroups.head
      }
      val build = singleModuleBuild().copy(moduleGroups = groups)
      val lines = DederPklRenderer.render(build).linesIterator.count(_.contains("zincOptions"))
      val isPipelined = renderedModules(build).map(m => m.id -> scalaMod(m).zincOptions.pipelining).toMap
      (lines, pipelining.indices.map(i => isPipelined(s"m$i")))
    }
    assertEquals(rendered(true, true, true), (1, Seq(true, true, true)))
    assertEquals(rendered(true, false, true), (2, Seq(true, false, true)))
    assertEquals(rendered(false, false, false), (0, Seq(false, false, false)))
  }

  test("testWorkingDir is rendered where it differs from Deder's default, or from the shared template") {
    val options = Seq("-deprecation", "-feature", "-unchecked", "-Wunused:all", "-Xfatal-warnings", "-Wvalue-discard")
    def group(name: String, inProjectRoot: Boolean, root: String = "") = {
      val module = emptyModule(scalacOptions = options).copy(testsRunInProjectRoot = inProjectRoot)
      val g = singleModuleBuild(name, module).moduleGroups.head
      g.copy(root = if root.isEmpty then name else root)
    }
    def rendered(groups: ModuleGroup*) = {
      val build = singleModuleBuild().copy(moduleGroups = groups)
      val lines = DederPklRenderer.render(build).linesIterator.count(_.contains("testWorkingDir"))
      val dirs = renderedModules(build).map(m => m.id -> scalaMod(m).testWorkingDir.toString).toMap
      (lines, groups.map(g => dirs(s"${g.builderVarName}-test")))
    }
    assertEquals(rendered(group("a", false)), (0, Seq("module")))
    assertEquals(rendered(group("a", true)), (1, Seq("project")))
    // the same directory
    assertEquals(rendered(group("a", true, root = ".")), (0, Seq("module")))
    assertEquals(
      rendered(group("a", true), group("b", true), group("c", true), group("d", false)),
      (2, Seq("project", "project", "project", "module"))
    )
  }

  test("javacOptions are present on rendered module") {
    val mod = emptyModule(javacOptions = Seq("-Xlint:unchecked"))
    val build = singleModuleBuild(jvmMod = mod)
    val m = scalaMod(findModule("myapp", renderedModules(build)))
    assertEquals(m.javacOptions.asScala.toSeq, Seq("-Xlint:unchecked"))
  }

  test("empty scalacOptions produces empty list") {
    val mod = emptyModule(scalacOptions = Seq.empty)
    val build = singleModuleBuild(jvmMod = mod)
    val m = scalaMod(findModule("myapp", renderedModules(build)))
    assert(m.scalacOptions.isEmpty)
  }

  test("empty javacOptions produces empty list") {
    val mod = emptyModule(javacOptions = Seq.empty)
    val build = singleModuleBuild(jvmMod = mod)
    val m = scalaMod(findModule("myapp", renderedModules(build)))
    assert(m.javacOptions.isEmpty)
  }

  // ---- deps / scalacPluginDeps / testDeps ----

  test("regular compile deps appear on main module only") {
    val d = dep("org.jsoup", "jsoup", "1.21.1")
    val mod = emptyModule(deps = Seq(d))
    val build = singleModuleBuild(jvmMod = mod)
    val main = scalaMod(findModule("myapp", renderedModules(build)))
    val test = scalaMod(findModule("myapp-test", renderedModules(build)))
    assert(main.deps.asScala.toSeq.contains("org.jsoup:jsoup:1.21.1"))
    // test module should NOT have the compile dep (it has its own munit dep)
    assert(!test.deps.asScala.toSeq.contains("org.jsoup:jsoup:1.21.1"))
  }

  test("compiler plugin deps appear in scalacPluginDeps on both main and test modules") {
    val pluginD = dep("org.wartremover", "wartremover", "3.5.0", crossVersion = "full")
    val mod = emptyModule(scalacPluginDeps = Seq(pluginD))
    val build = singleModuleBuild(jvmMod = mod)
    val main = scalaMod(findModule("myapp", renderedModules(build)))
    val test = scalaMod(findModule("myapp-test", renderedModules(build)))
    assert(main.scalacPluginDeps.asScala.toSeq.contains("org.wartremover:::wartremover:3.5.0"))
    assert(test.scalacPluginDeps.asScala.toSeq.contains("org.wartremover:::wartremover:3.5.0"))
  }

  test("regular test template inherits compiler plugin deps") {
    val pluginD = dep("org.wartremover", "wartremover", "3.5.0", crossVersion = "full")
    val mod = emptyModule(scalacPluginDeps = Seq(pluginD))
    val build = singleModuleBuild(jvmMod = mod)

    val rendered = DederPklRenderer.render(build)
    assert(rendered.contains("""testTemplate = (template.asTest()) {"""))
    val test = scalaMod(findBy("-test", renderedModules(build)))
    assertEquals(test.scalacPluginDeps.asScala.toSeq, Seq("org.wartremover:::wartremover:3.5.0"))
  }

  test("test deps appear on test module only") {
    val testD = dep("org.scalameta", "munit", "1.2.1", crossVersion = "binary")
    val mod = emptyModule(testDeps = Seq(testD))
    val build = singleModuleBuild(jvmMod = mod)
    val main = scalaMod(findModule("myapp", renderedModules(build)))
    val test = scalaMod(findModule("myapp-test", renderedModules(build)))
    assert(main.deps.asScala.toSeq.isEmpty, s"main deps should be empty, got ${main.deps}")
    assert(test.deps.asScala.toSeq.contains("org.scalameta::munit:1.2.1"))
  }

  // ---- moduleDeps ----

  test("compile-scoped moduleDeps reference existing module") {
    val libMod = emptyModule()
    val appMod = emptyModule(moduleDeps = Seq(ModuleDepRef("lib", "main", isTest = false)))
    val lib = ModuleGroup("lib", ".", DederProject.DirLayout.SBT, Seq.empty,
      libMod, None, None, false, false, false, false)
    val app = ModuleGroup("app", ".", DederProject.DirLayout.SBT, Seq.empty,
      appMod, None, None, false, false, false, false)
    val build = DederBuild(Seq(lib, app), Seq.empty)
    val mods = renderedModules(build)
    val appMain = scalaMod(findModule("app", mods))
    val depIds = appMain.moduleDeps.asScala.toSeq.map(_.id)
    assert(depIds.contains("lib"), s"app should depend on lib, got: $depIds")
  }

  test("test-scoped moduleDeps reference test module") {
    val libMod = emptyModule()
    val appMod = emptyModule(testModuleDeps = Seq(ModuleDepRef("lib", "main", isTest = true)))
    val lib = ModuleGroup("lib", ".", DederProject.DirLayout.SBT, Seq.empty,
      libMod, None, None, false, false, false, false)
    val app = ModuleGroup("app", ".", DederProject.DirLayout.SBT, Seq.empty,
      appMod, None, None, false, false, false, false)
    val build = DederBuild(Seq(lib, app), Seq.empty)
    val mods = renderedModules(build)
    val appTest = scalaMod(findModule("app-test", mods))
    val depIds = appTest.moduleDeps.asScala.toSeq.map(_.id)
    assert(depIds.contains("lib-test"), s"app-test should depend on lib-test, got: $depIds")
  }

  // ---- repositories ----

  test("custom repositories appear in project") {
    val build = singleModuleBuild().copy(repositories =
      Seq(RepositoryDef("https://repo.example.com/maven"))
    )
    val project = evaluateRender(build)
    assertEquals(project.repositories.asScala.length, 1)
    assertEquals(project.repositories.get(0).url, "https://repo.example.com/maven")
  }

  // ---- publish ----

  test("publish info sets pomSettings on module") {
    val mod = emptyModule(publish =
      Some(PublishInfo(
        organization = "com.example", artifactName = "myapp", version = "1.0.0",
        description = Some("A test app"), homepage = Some("https://example.com"),
        developers = Seq(DeveloperDef(Some("dev1"), Some("Dev One"), Some("dev1@example.com"))),
        licenses = Seq(LicenseDef("MIT", "https://opensource.org/licenses/MIT")),
        scmInfo = None
      ))
    )
    val build = singleModuleBuild(jvmMod = mod)
    val m = findModule("myapp", renderedModules(build))
    val pom = m.asInstanceOf[JavaModule].pomSettings
    assertEquals(pom.groupId, "com.example")
    assertEquals(pom.version, "1.0.0")
    assertEquals(pom.description, "A test app")
  }

  test("descriptions and license names can have line breaks and quotes") {
    val text = "A \"test\" app\n  with a \\ and \\(more)"
    def group(name: String, description: String) = singleModuleBuild(
      name,
      emptyModule(publish =
        Some(PublishInfo("org.example", name, "1.0.0", Some(description), None, Seq.empty, Seq(LicenseDef(text, "https://example.org")), None))
      )
    ).moduleGroups.head.copy(root = name)
    // alone, with a shared description, and with its own one
    for groups <- Seq(Seq("one" -> text), Seq("one" -> text, "two" -> text), Seq("one" -> text, "two" -> "Two")) do {
      val mods = renderedModules(DederBuild(groups.map(group(_, _)), Seq.empty))
      for (name, description) <- groups do {
        val pom = findModule(name, mods).asInstanceOf[JavaModule].pomSettings
        assertEquals((pom.description, pom.licenses.get(0).name), (description, text))
      }
    }
  }

  // ---- cross-version .map() rendering ----

  test("cross-version single module renders correct module IDs per version") {
    val versions = Seq("2.12.21", "2.13.18")
    val group = concreteCrossGroup("lib", versions,
      slices = versions.map(v => (v, "main", emptyModule(scalaVersion = v)))
    )
    val build = DederBuild(Seq(group), Seq.empty)
    val rendered = DederPklRenderer.render(build)
    assert(rendered.contains("testId = \"lib-jvm-test-\\(sv)\""))
    val ids = renderedModuleIds(build)
    assertEquals(
      ids.sorted,
      Seq("lib-jvm-2.12.21", "lib-jvm-2.13.18", "lib-jvm-test-2.12.21", "lib-jvm-test-2.13.18")
    )
  }

  test("cross-version multi-module resolves moduleDeps via find filter") {
    val versions = Seq("2.12.21", "2.13.18")
    val lib = concreteCrossGroup("lib", versions,
      slices = versions.map(v => (v, "main", emptyModule(scalaVersion = v)))
    )
    val app = concreteCrossGroup("app", versions,
      slices = versions.map(v =>
        (v, "main", emptyModule(scalaVersion = v,
          moduleDeps = Seq(ModuleDepRef("lib", "main", targetScalaVersion = Some(v), isTest = false))))
      )
    )
    val build = DederBuild(Seq(lib, app), Seq.empty)
    val rendered = DederPklRenderer.render(build)
    assert(rendered.contains("""libModules.find((m) -> m.id == "lib-jvm-\(sv)")"""))
    val mods = renderedModules(build)
    assertEquals(mods.length, 8) // 2 groups × 2 versions × 2 (main+test)
    // app main modules should depend on corresponding lib main module
    val app212 = scalaMod(findBy("app-jvm-2.12.21", mods))
    val app213 = scalaMod(findBy("app-jvm-2.13.18", mods))
    assert(app212.moduleDeps.asScala.toSeq.map(_.id).contains("lib-jvm-2.12.21"))
    assert(app213.moduleDeps.asScala.toSeq.map(_.id).contains("lib-jvm-2.13.18"))
  }

  test("cross-version cross-platform uses id without version placeholder in builder") {
    val versions = Seq("2.12.21")
    val coreMod = emptyModule(scalaVersion = "2.12.21")
    val jsMod = emptyModule(scalaVersion = "2.12.21", scalaJsVersion = Some("1.18.2"))
    val nativeMod = emptyModule(scalaVersion = "2.12.21", scalaNativeVersion = Some("0.5.10"))
    val group = concreteCrossGroup("core", versions,
      layout = DederProject.DirLayout.SBT_CROSS_FULL,
      slices = Seq(
        ("2.12.21", "jvm", coreMod),
        ("2.12.21", "js", jsMod),
        ("2.12.21", "native", nativeMod)
      )
    )
    val build = DederBuild(Seq(group), Seq.empty)
    val ids = renderedModuleIds(build)
    // version always last
    assertEquals(ids.sorted, Seq(
      "core-js-2.12.21", "core-js-test-2.12.21",
      "core-jvm-2.12.21", "core-jvm-test-2.12.21",
      "core-native-2.12.21", "core-native-test-2.12.21"
    ))
  }

  test("cross-platform moduleDeps resolve to matching platform modules") {
    val versions = Seq("3.3.5")
    val lib = concreteCrossGroup(
      "lib",
      versions,
      layout = DederProject.DirLayout.SBT_CROSS_FULL,
      slices = Seq(
        ("3.3.5", "jvm", emptyModule(scalaVersion = "3.3.5")),
        ("3.3.5", "js", emptyModule(scalaVersion = "3.3.5", scalaJsVersion = Some("1.18.2"))),
        ("3.3.5", "native", emptyModule(scalaVersion = "3.3.5", scalaNativeVersion = Some("0.5.10")))
      )
    )
    val app = concreteCrossGroup(
      "app",
      versions,
      layout = DederProject.DirLayout.SBT_CROSS_FULL,
      slices = Seq(
        ("3.3.5", "jvm", emptyModule(scalaVersion = "3.3.5", moduleDeps = Seq(ModuleDepRef("lib", "jvm", targetScalaVersion = Some("3.3.5"), isTest = false)))),
        ("3.3.5", "js", emptyModule(scalaVersion = "3.3.5", scalaJsVersion = Some("1.18.2"), moduleDeps = Seq(ModuleDepRef("lib", "js", targetScalaVersion = Some("3.3.5"), isTest = false)))),
        ("3.3.5", "native", emptyModule(scalaVersion = "3.3.5", scalaNativeVersion = Some("0.5.10"), moduleDeps = Seq(ModuleDepRef("lib", "native", targetScalaVersion = Some("3.3.5"), isTest = false))))
      )
    )
    val build = DederBuild(Seq(lib, app), Seq.empty)
    val mods = renderedModules(build)

    val appJvm = scalaMod(findBy("app-jvm-3.3.5", mods))
    val appJs = scalaMod(findBy("app-js-3.3.5", mods))
    val appNative = scalaMod(findBy("app-native-3.3.5", mods))

    assert(appJvm.moduleDeps.asScala.toSeq.map(_.id).contains("lib-jvm-3.3.5"))
    assert(appJs.moduleDeps.asScala.toSeq.map(_.id).contains("lib-js-3.3.5"))
    assert(appNative.moduleDeps.asScala.toSeq.map(_.id).contains("lib-native-3.3.5"))
  }

  test("cross-version module dep on non-cross module uses direct accessor") {
    val versions = Seq("2.12.21", "2.13.18")
    val lib = ModuleGroup("lib", ".", DederProject.DirLayout.SBT, Seq.empty,
      emptyModule(scalaVersion = "2.12.21"), None, None, false, false, false, false)
    val app = concreteCrossGroup("app", versions,
      slices = versions.map(v =>
        (v, "main", emptyModule(scalaVersion = v,
          moduleDeps = Seq(ModuleDepRef("lib", "main", isTest = false))))
      )
    )
    val build = DederBuild(Seq(lib, app), Seq.empty)
    val mods = renderedModules(build)
    val app212 = scalaMod(findBy("app-jvm-2.12.21", mods))
    val app213 = scalaMod(findBy("app-jvm-2.13.18", mods))
    // both should depend on the plain non-cross lib module (direct accessor)
    assert(app212.moduleDeps.asScala.toSeq.map(_.id).contains("lib"))
    assert(app213.moduleDeps.asScala.toSeq.map(_.id).contains("lib"))
  }

  test("cross-version test module dep resolves to aligned test module id") {
    val versions = Seq("2.12.21", "2.13.18")
    val lib = concreteCrossGroup("lib", versions,
      slices = versions.map(v =>
        (v, "main", emptyModule(scalaVersion = v))
      )
    )
    val appWithTestDeps = concreteCrossGroup("app", versions,
      slices = versions.map(v =>
        (v, "main", emptyModule(scalaVersion = v,
          testModuleDeps = Seq(ModuleDepRef("lib", "main", targetScalaVersion = Some(v), isTest = true))))
      )
    )
    val build = DederBuild(Seq(lib, appWithTestDeps), Seq.empty)
    val mods = renderedModules(build)
    val app212Test = scalaMod(findBy("app-jvm-test-2.12.21", mods))
    val app213Test = scalaMod(findBy("app-jvm-test-2.13.18", mods))
    assert(app212Test.moduleDeps.asScala.toSeq.map(_.id).contains("lib-jvm-test-2.12.21"))
    assert(app213Test.moduleDeps.asScala.toSeq.map(_.id).contains("lib-jvm-test-2.13.18"))
  }

  // ---- cross-version when-clauses ----

  test("version-specific deps differ per version") {
    val versions = Seq("2.12.21", "2.13.18")
    val group = concreteCrossGroup("lib", versions,
      slices = Seq(
        ("2.12.21", "main", emptyModule(scalaVersion = "2.12.21")),
        ("2.13.18", "main", emptyModule(scalaVersion = "2.13.18",
          deps = Seq(dep("org.typelevel", "cats-core", "2.12.0", crossVersion = "binary"))
        ))
      )
    )
    val build = DederBuild(Seq(group), Seq.empty)
    val mods = renderedModules(build)
    val lib212 = scalaMod(findBy("lib-jvm-2.12.21", mods))
    val lib213 = scalaMod(findBy("lib-jvm-2.13.18", mods))
    assert(lib212.deps.isEmpty, s"lib-jvm-2.12.21 should have no deps, got: ${lib212.deps}")
    assert(lib213.deps.asScala.toSeq.contains("org.typelevel::cats-core:2.12.0"))
  }

  test("version-specific moduleDeps differ per version") {
    val versions = Seq("2.12.21", "2.13.18")
    val other = concreteCrossGroup("other", versions,
      slices = versions.map(v => (v, "main", emptyModule(scalaVersion = v)))
    )
    val lib = concreteCrossGroup("lib", versions,
      slices = Seq(
        ("2.12.21", "main", emptyModule(scalaVersion = "2.12.21")),
        ("2.13.18", "main", emptyModule(scalaVersion = "2.13.18",
          moduleDeps = Seq(ModuleDepRef("other", "main", targetScalaVersion = Some("2.13.18"), isTest = false))
        ))
      )
    )
    val build = DederBuild(Seq(other, lib), Seq.empty)
    val mods = renderedModules(build)
    val lib212 = scalaMod(findBy("lib-jvm-2.12.21", mods))
    val lib213 = scalaMod(findBy("lib-jvm-2.13.18", mods))
    assert(lib212.moduleDeps.isEmpty, s"lib-jvm-2.12.21 should have no moduleDeps, got: ${lib212.moduleDeps}")
    assert(lib213.moduleDeps.asScala.toSeq.map(_.id).contains("other-jvm-2.13.18"))
  }

  test("version-specific scalacOptions differ per version") {
    val versions = Seq("2.12.21", "2.13.18")
    val group = concreteCrossGroup("lib", versions,
      slices = Seq(
        ("2.12.21", "main", emptyModule(scalaVersion = "2.12.21",
          scalacOptions = Seq("-deprecation"))),
        ("2.13.18", "main", emptyModule(scalaVersion = "2.13.18",
          scalacOptions = Seq("-deprecation", "-Xsource:3")))
      )
    )
    val build = DederBuild(Seq(group), Seq.empty)
    val mods = renderedModules(build)
    val lib212 = scalaMod(findBy("lib-jvm-2.12.21", mods))
    val lib213 = scalaMod(findBy("lib-jvm-2.13.18", mods))
    assertEquals(lib212.scalacOptions.asScala.toSeq, Seq("-deprecation"))
    assertEquals(lib213.scalacOptions.asScala.toSeq, Seq("-deprecation", "-Xsource:3"))
  }

  test("compiler options stay in the order they have in each version") {
    val optionsByVersion = Seq(
      "2.12.21" -> Seq("-deprecation", "-Xfatal-warnings", "-Xlint", "-Wconf:any:silent", "-explain"),
      "2.13.18" -> Seq("-deprecation", "-Xlint", "-Wconf:any:silent", "-Xsource:3", "-explain"),
      "3.3.9" -> Seq("-new-syntax", "-explain", "-deprecation", "-Wconf:any:silent")
    )
    val group = concreteCrossGroup("lib", optionsByVersion.map(_._1),
      slices = optionsByVersion.map((v, options) => (v, "main", emptyModule(scalaVersion = v, scalacOptions = options)))
    )
    val pkl = DederPklRenderer.render(DederBuild(Seq(group), Seq.empty))
    val mods = renderedModules(DederBuild(Seq(group), Seq.empty))
    for (v, options) <- optionsByVersion do
      assertEquals(scalaMod(findBy(s"lib-jvm-$v", mods)).scalacOptions.asScala.toSeq, options, pkl)
    // shared by all versions
    assertEquals("-Wconf".r.findAllIn(pkl).size, 1, pkl)
  }

  test("options that don't affect others need only one block for each version") {
    val optionsByVersion = Seq(
      "2.13.18" -> Seq("-release", "8", "-Wconf:a", "-language:implicitConversions", "-Xlint", "-encoding", "utf8"),
      "3.3.9" -> Seq("-encoding", "utf8", "-Wconf:a", "-new-syntax", "-release", "17", "-language:implicitConversions")
    )
    val group = concreteCrossGroup("lib", optionsByVersion.map(_._1),
      slices = optionsByVersion.map((v, options) => (v, "main", emptyModule(scalaVersion = v, scalacOptions = options)))
    )
    val build = DederBuild(Seq(group), Seq.empty)
    val pkl = DederPklRenderer.render(build)
    assertEquals("when \\(".r.findAllIn(pkl).size, 2, pkl)
    val mods = renderedModules(build)
    val options = optionsByVersion.map((v, _) => scalaMod(findBy(s"lib-jvm-$v", mods)).scalacOptions.asScala.toSeq)
    assertEquals(options, Seq(
      Seq("-language:implicitConversions", "-encoding", "utf8", "-Wconf:a", "-release", "8", "-Xlint"),
      Seq("-language:implicitConversions", "-encoding", "utf8", "-Wconf:a", "-release", "17", "-new-syntax")
    ))
  }

  test("a repeated option stays in its place") {
    val versions = Seq("2.13.18", "3.3.9")
    val group = concreteCrossGroup("lib", versions, slices = Seq(
      ("2.13.18", "main", emptyModule(scalaVersion = "2.13.18", scalacOptions = Seq("-release", "8", "-release", "11"))),
      ("3.3.9", "main", emptyModule(scalaVersion = "3.3.9", scalacOptions = Seq("-release", "11")))
    ))
    val mods = renderedModules(DederBuild(Seq(group), Seq.empty))
    assertEquals(scalaMod(findBy("lib-jvm-2.13.18", mods)).scalacOptions.asScala.toSeq, Seq("-release", "8", "-release", "11"))
  }

  test("versions with the same settings share them, and other platforms only add what is different") {
    val versions = Seq("2.12.21", "2.13.18", "3.7.4")
    def options(v: String) = Seq("-deprecation") ++ Seq(if v.startsWith("2.") then "-Xlint" else "-new-syntax")
    def js(v: String, extra: String) =
      emptyModule(scalaVersion = v, scalacOptions = options(v) ++ Seq(extra)).copy(scalaJsVersion = Some("1.22.0"))
    val group = concreteCrossGroup("lib", versions, layout = DederProject.DirLayout.SBT_CROSS_FULL,
      slices = versions.flatMap { v =>
        Seq((v, "jvm", emptyModule(scalaVersion = v, scalacOptions = options(v))), (v, "js", js(v, "-Xjs-only")))
      }
    )
    val build = DederBuild(Seq(group), Seq.empty)
    val pkl = DederPklRenderer.render(build)
    assertEquals("-Xlint".r.findAllIn(pkl).size, 1, pkl)
    assertEquals("-Xjs-only".r.findAllIn(pkl).size, 1, pkl)
    assert(pkl.contains("""when (sv.startsWith("2."))"""), pkl)
    val mods = renderedModules(build)
    for v <- versions do {
      assertEquals(scalaMod(findModule(s"lib-jvm-$v", mods)).scalacOptions.asScala.toSeq, options(v))
      assertEquals(scalaMod(findModule(s"lib-js-$v", mods)).scalacOptions.asScala.toSet, (options(v) ++ Seq("-Xjs-only")).toSet)
    }
  }

  // ---- cross-version sparse / partial platforms ----

  test("platforms that a Scala version does not have are left out") {
    val versions = Seq("2.12.21", "2.13.18")
    val jvm213 = emptyModule(scalaVersion = "2.13.18")
    val js212 = emptyModule(scalaVersion = "2.12.21", scalaJsVersion = Some("1.18.2"))
    val js213 = emptyModule(scalaVersion = "2.13.18", scalaJsVersion = Some("1.18.2"))
    val native212 = emptyModule(scalaVersion = "2.12.21", scalaNativeVersion = Some("0.5.10"))
    val native213 = emptyModule(scalaVersion = "2.13.18", scalaNativeVersion = Some("0.5.10"))
    val group = concreteCrossGroup("core", versions,
      layout = DederProject.DirLayout.SBT_CROSS_FULL,
      slices = Seq(
        ("2.12.21", "js", js212),
        ("2.12.21", "native", native212),
        ("2.13.18", "jvm", jvm213),
        ("2.13.18", "js", js213),
        ("2.13.18", "native", native213)
      )
    )
    val build = DederBuild(Seq(group), Seq.empty)
    val ids = renderedModuleIds(build)
    // 2 versions × 3 platforms × 2 (main+test) = 12, but jvm missing for 2.12.21 → 10?
    assertEquals(ids.length, 10)
  }

  // ---- tpolecat / typelevel template handling ----

  test("tpolecat detected: scalacOptions reflect template minus provided options") {
    val mod = emptyModule(scalacOptions = Seq("-deprecation"))
    val build = DederBuild(
      moduleGroups = Seq(
        ModuleGroup("lib", ".", DederProject.DirLayout.SBT, Seq("2.13.18"),
          mod, None, None, false, false, usesTpolecat = true, usesTypelevel = false)
      ),
      repositories = Seq.empty
    )
    val result = DederPklRenderer.render(build)
    // header check is a string assertion (format-sensitive)
    assert(result.contains("""import "@deder/DederTpolecat.pkl""""))
    assert(result.contains("DederTpolecat.devForVersion(sv)"))
    val mods = renderedModules(build)
    val libMod = scalaMod(findBy("lib-jvm-2.13.18", mods))
    // -deprecation is not in tpolecat template → rendered as user addition
    assert(libMod.scalacOptions.asScala.toSeq.contains("-deprecation"))
  }

  // the templates without `Dev` add fatal warnings when CI is set, but sbt-tpolecat doesn't look at it
  test("tpolecat: warnings are fatal only if they are in the sbt build") {
    for (version, fatalOption) <- Seq("3.7.4" -> "-Werror", "2.13.18" -> "-Werror", "2.12.21" -> "-Xfatal-warnings")
    do {
      def rendered(scalacOptions: Seq[String]) = {
        val mod = emptyModule(scalaVersion = version, scalacOptions = scalacOptions)
        val build = DederBuild(
          Seq(ModuleGroup("lib", ".", DederProject.DirLayout.SBT, Seq.empty,
            mod, None, None, false, false, usesTpolecat = true, usesTypelevel = false)),
          Seq.empty
        )
        val versionKey = if version.startsWith("3") then "3" else version.split("\\.").take(2).mkString
        assert(DederPklRenderer.render(build).contains(s"(DederTpolecat.tpolecatScala${versionKey}Dev)"))
        scalaMod(findModule("lib", renderedModules(build))).scalacOptions.asScala.toSeq
      }
      assert(!rendered(Seq("-deprecation")).contains(fatalOption))
      assertEquals(rendered(Seq("-deprecation", fatalOption)).count(_ == fatalOption), 1)
    }
  }

  test("typelevel detected: scalacOptions use typelevel template") {
    val mod = emptyModule()
    val build = DederBuild(
      moduleGroups = Seq(
        ModuleGroup("lib", ".", DederProject.DirLayout.SBT, Seq.empty,
          mod, None, None, false, false, usesTpolecat = false, usesTypelevel = true)
      ),
      repositories = Seq.empty
    )
    val result = DederPklRenderer.render(build)
    assert(result.contains("""import "@deder/DederTypelevel.pkl""""))
    assert(result.contains("(DederTypelevel.typelevelScala"))
    val mods = renderedModules(build)
    val libMod = scalaMod(findModule("lib", mods))
    // typelevel template provides scalacOptions
    assert(libMod.scalacOptions.asScala.toSeq.nonEmpty)
  }

  test("neither tpolecat nor typelevel: scalacOptions come directly from user") {
    val mod = emptyModule(scalacOptions = Seq("-deprecation"))
    val build = DederBuild(
      moduleGroups = Seq(
        ModuleGroup("lib", ".", DederProject.DirLayout.SBT, Seq.empty,
          mod, None, None, false, false, usesTpolecat = false, usesTypelevel = false)
      ),
      repositories = Seq.empty
    )
    val mods = renderedModules(build)
    val libMod = scalaMod(findModule("lib", mods))
    assertEquals(libMod.scalacOptions.asScala.toSeq, Seq("-deprecation"))
  }

  test("cross-version with tpolecat emits per-version template deltas") {
    val mods = Seq(
      ConcreteModule("proj1", "2.13.18", "main",
        emptyModule(scalaVersion = "2.13.18", scalacOptions = Seq("-deprecation"))),
      ConcreteModule("proj1", "3.7.4", "main",
        emptyModule(scalaVersion = "3.7.4", scalacOptions = Seq("-deprecation", "-Werror")))
    )
    val g = ModuleGroup("core", ".", DederProject.DirLayout.DEFAULT,
      Seq("2.13.18", "3.7.4"), concreteModules = mods, usesTpolecat = true)
    val build = DederBuild(Seq(g), Seq.empty)
    val rmods = renderedModules(build)
    val m213 = scalaMod(findBy("core-jvm-2.13.18", rmods))
    val m374 = scalaMod(findBy("core-jvm-3.7.4", rmods))
    assert(m213.scalacOptions.asScala.toSeq.contains("-deprecation"))
    assert(m374.scalacOptions.asScala.toSeq.contains("-Werror"))
  }

  test("typelevel: JS and Native modules have their own Scala, platform and dependency versions") {
    val jsDep = dep("org.scalameta", "munit", "1.2.1", crossVersion = "binary", platform = Some("ScalaJS"))
    // also with one Scala version, then the preset must not decide the versions
    for versions <- Seq(Seq("2.13.18", "3.7.4"), Seq("2.13.18")) do {
      val slices = versions.flatMap { v =>
        Seq(
          (v, "jvm", emptyModule(scalaVersion = v)),
          (v, "js", emptyModule(scalaVersion = v, scalaJsVersion = Some("1.22.0"), testDeps = Seq(jsDep))),
          (v, "native", emptyModule(scalaVersion = v, scalaNativeVersion = Some("0.5.10")))
        )
      }
      val group = concreteCrossGroup("core", if versions.size > 1 then versions else Seq.empty, slices,
        layout = DederProject.DirLayout.SBT_CROSS_FULL).copy(usesTypelevel = true)
      val mods = renderedModules(DederBuild(Seq(group), Seq.empty))
      assertEquals(mods.length, versions.size * 6)
      for v <- versions do {
        val js = findModule(s"core-js-$v", mods).asInstanceOf[ScalaJsModule]
        val jsTest = findModule(s"core-js-test-$v", mods).asInstanceOf[ScalaJsTestModule]
        val native = findModule(s"core-native-$v", mods).asInstanceOf[ScalaNativeModule]
        assertEquals((js.scalaVersion, js.scalaJsVersion), (v, "1.22.0"))
        assertEquals((jsTest.scalaVersion, jsTest.scalaJsVersion), (v, "1.22.0"))
        assertEquals(jsTest.deps.asScala.toSeq, Seq("org.scalameta::munit::1.2.1"))
        assertEquals((native.scalaVersion, native.scalaNativeVersion), (v, "0.5.10"))
      }
    }
  }

  test("each Scala version and platform keeps its own options, sources, plugins and test deps") {
    val paradise = dep("org.scalamacros", "paradise", "2.1.1", crossVersion = "full")
    val munit = dep("org.scalameta", "munit", "1.2.1", crossVersion = "binary")
    val testkit = dep("ch.epfl.scala", "scalafix-testkit", "0.14.7", crossVersion = "full")
    val m212 = emptyModule(scalaVersion = "2.12.21", scalacOptions = Seq("-encoding", "UTF-8", "-release", "8"),
      scalacPluginDeps = Seq(paradise), testDeps = Seq(munit, testkit))
      .copy(sources = Seq("js-jvm/src"), testSources = Seq("js-jvm/test"))
    val m3 = emptyModule(scalaVersion = "3.7.4", scalacOptions = Seq("-encoding", "UTF-8", "-java-output-version", "8"),
      testDeps = Seq(munit)).copy(sources = Seq("js-jvm/src"))
    def js(m: ModuleDef) = m.copy(scalaJsVersion = Some("1.22.0"), sources = Seq("js-jvm/src", "js-native/src"))
    val group = concreteCrossGroup("core", Seq("2.12.21", "3.7.4"), layout = DederProject.DirLayout.SBT_CROSS_FULL,
      slices = Seq(("2.12.21", "jvm", m212), ("2.12.21", "js", js(m212)), ("3.7.4", "jvm", m3), ("3.7.4", "js", js(m3))))
    val mods = renderedModules(DederBuild(Seq(group), Seq.empty))
    // no made up Native modules
    assertEquals(mods.length, 8)
    def mod(id: String) = scalaMod(findModule(id, mods))
    def extraDirs(id: String) = mod(id).sources.asScala.toSeq.filter(d => d.startsWith("js-"))

    assertEquals(mod("core-jvm-2.12.21").scalacOptions.asScala.toSeq, Seq("-encoding", "UTF-8", "-release", "8"))
    assertEquals(mod("core-js-3.7.4").scalacOptions.asScala.toSeq, Seq("-encoding", "UTF-8", "-java-output-version", "8"))
    assertEquals(mod("core-jvm-test-2.12.21").scalacPluginDeps.size, 1)
    assertEquals(mod("core-jvm-test-3.7.4").scalacPluginDeps.size, 0)
    assertEquals(mod("core-jvm-test-2.12.21").deps.size, 2)
    assertEquals(mod("core-jvm-test-3.7.4").deps.asScala.toSeq, Seq("org.scalameta::munit:1.2.1"))
    assertEquals(extraDirs("core-jvm-2.12.21"), Seq("js-jvm/src"))
    assertEquals(extraDirs("core-js-2.12.21"), Seq("js-jvm/src", "js-native/src"))
    // tests don't compile the main sources again
    assertEquals(extraDirs("core-jvm-test-2.12.21"), Seq("js-jvm/test"))
    assertEquals(extraDirs("core-jvm-test-3.7.4"), Seq.empty)
  }

  test("a Scala.js project without other platforms is a Scala.js module, also as a dependency") {
    for versions <- Seq(Seq("2.13.18", "3.7.4"), Seq("3.7.4")) do {
      val crossVersions = if versions.size > 1 then versions else Seq.empty
      def group(name: String, refs: String => Seq[ModuleDepRef], testRefs: String => Seq[ModuleDepRef]) =
        concreteCrossGroup(name, crossVersions, versions.map { v =>
          (v, "js", emptyModule(scalaVersion = v, scalaJsVersion = Some("1.22.0"), moduleDeps = refs(v), testModuleDeps = testRefs(v)))
        })
      def ref(isTest: Boolean)(v: String) = Seq(ModuleDepRef("dom", "js", Some(v), isTest = isTest))
      val mods = renderedModules(DederBuild(
        Seq(group("dom", _ => Seq.empty, _ => Seq.empty), group("app", ref(isTest = false), ref(isTest = true))), Seq.empty))
      assertEquals(mods.length, versions.size * 4)
      assert(mods.forall(m => m.isInstanceOf[ScalaJsModule] || m.isInstanceOf[ScalaJsTestModule]), mods.map(_.`type`))
      val v = versions.last
      val (app, appTest) = if versions.size > 1 then (s"app-js-$v", s"app-js-$v-test") else ("app", "app-test")
      assertEquals(findModule(app, mods).moduleDeps.asScala.toSeq.map(_.id), Seq(app.replace("app", "dom")))
      assert(findModule(appTest, mods).moduleDeps.asScala.exists(_.id == appTest.replace("app", "dom")))
    }
  }

  test("options that clash with the preset replace its options, others are added to them") {
    def options(own: Seq[String]) = {
      val group = ModuleGroup("lib", ".", DederProject.DirLayout.SBT, Seq.empty,
        emptyModule(scalaVersion = "3.7.4", scalacOptions = own), None, None, false, false,
        usesTpolecat = false, usesTypelevel = true)
      scalaMod(findModule("lib", renderedModules(DederBuild(Seq(group), Seq.empty)))).scalacOptions.asScala.toSeq
    }
    // sbt-typelevel sets this in builds that have Scala 2 too, the preset has -Ykind-projector:underscores
    val clashing = Seq("-encoding", "UTF-8", "-Xkind-projector", "-Wunused:all")
    assertEquals(options(clashing), clashing)
    val added = options(Seq("-encoding", "UTF-8", "-Wunused:all", "-release", "17"))
    assert(clue(added).contains("-Ykind-projector:underscores"))
    assert(added.endsWith(Seq("-Wunused:all", "-release", "17")))
    assertEquals(added.count(_ == "-encoding"), 1)
    assert(!added.contains("UTF-8"))
  }

  test("typelevel cross-version falls back js/native moduleDeps from jvm deps when missing") {
    val versions = Seq("2.13.18", "3.7.4")
    val depSlices = for {
      sv <- versions
      platform <- Seq("jvm", "js", "native")
    } yield ConcreteModule(
      sbtProjectId = s"dep-$platform-$sv",
      scalaVersion = sv,
      platform = platform,
      module = emptyModule(
        scalaVersion = sv,
        scalaJsVersion = Option.when(platform == "js")("1.18.2"),
        scalaNativeVersion = Option.when(platform == "native")("0.5.10")
      )
    )
    val depGroup = ModuleGroup(
      builderVarName = "dep",
      root = ".",
      layout = DederProject.DirLayout.SBT_CROSS_FULL,
      crossScalaVersions = versions,
      concreteModules = depSlices
    )

    val appSlices = for {
      sv <- versions
      platform <- Seq("jvm", "js", "native")
    } yield {
      val jvmDeps = Seq(ModuleDepRef("dep", "jvm", Some(sv), isTest = false))
      val jvmTestDeps = Seq(ModuleDepRef("dep", "jvm", Some(sv), isTest = true))
      ConcreteModule(
        sbtProjectId = s"app-$platform-$sv",
        scalaVersion = sv,
        platform = platform,
        module = emptyModule(
          scalaVersion = sv,
          moduleDeps = Option.when(platform == "jvm")(jvmDeps).getOrElse(Seq.empty),
          testModuleDeps = Option.when(platform == "jvm")(jvmTestDeps).getOrElse(Seq.empty),
          scalaJsVersion = Option.when(platform == "js")("1.18.2"),
          scalaNativeVersion = Option.when(platform == "native")("0.5.10")
        )
      )
    }
    val appGroup = ModuleGroup(
      builderVarName = "app",
      root = ".",
      layout = DederProject.DirLayout.SBT_CROSS_FULL,
      crossScalaVersions = versions,
      concreteModules = appSlices,
      usesTypelevel = true
    )
    val rendered = DederPklRenderer.render(DederBuild(Seq(depGroup, appGroup), Seq.empty))

    assert(rendered.contains("""depModules.find((m) -> m.id == "dep-js-\(sv)")"""))
    assert(rendered.contains("""depModules.find((m) -> m.id == "dep-native-\(sv)")"""))
    assert(rendered.contains("""depModules.find((m) -> m.id == "dep-js-test-\(sv)")"""))
    assert(rendered.contains("""depModules.find((m) -> m.id == "dep-native-test-\(sv)")"""))
  }

  test("typelevel templates keep compiler plugin deps on test modules") {
    val pluginD = dep("org.wartremover", "wartremover", "3.5.0", crossVersion = "full")
    val build = DederBuild(
      moduleGroups = Seq(
        ModuleGroup(
          builderVarName = "core",
          root = ".",
          layout = DederProject.DirLayout.SBT,
          crossScalaVersions = Seq.empty,
          jvmModule = emptyModule(scalacPluginDeps = Seq(pluginD)),
          jsModule = None,
          nativeModule = None,
          hasJsModule = false,
          hasNativeModule = false,
          usesTpolecat = false,
          usesTypelevel = true
        )
      ),
      repositories = Seq.empty
    )

    val modules = renderedModules(build)
    val main = scalaMod(findModule("core", modules))
    val test = scalaMod(findModule("core-test", modules))

    assert(main.scalacPluginDeps.asScala.toSeq.contains("org.wartremover:::wartremover:3.5.0"))
    assert(test.scalacPluginDeps.asScala.toSeq.contains("org.wartremover:::wartremover:3.5.0"))
  }

  test("tpolecat templates keep compiler plugin deps on test modules") {
    val pluginD = dep("org.wartremover", "wartremover", "3.5.0", crossVersion = "full")
    val build = DederBuild(
      moduleGroups = Seq(
        ModuleGroup(
          builderVarName = "core",
          root = ".",
          layout = DederProject.DirLayout.SBT,
          crossScalaVersions = Seq.empty,
          jvmModule = emptyModule(scalacPluginDeps = Seq(pluginD)),
          jsModule = None,
          nativeModule = None,
          hasJsModule = false,
          hasNativeModule = false,
          usesTpolecat = true,
          usesTypelevel = false
        )
      ),
      repositories = Seq.empty
    )

    val modules = renderedModules(build)
    val main = scalaMod(findModule("core", modules))
    val test = scalaMod(findModule("core-test", modules))

    assert(main.scalacPluginDeps.asScala.toSeq.contains("org.wartremover:::wartremover:3.5.0"))
    assert(test.scalacPluginDeps.asScala.toSeq.contains("org.wartremover:::wartremover:3.5.0"))
  }

  test("typelevel test template does not re-emit predefined scala2 plugins") {
    val betterMonadicFor = dep("com.olegpy", "better-monadic-for", "0.3.1", crossVersion = "binary")
    val kindProjector = dep("org.typelevel", "kind-projector", "0.13.3", crossVersion = "full")
    val build = DederBuild(
      moduleGroups = Seq(
        ModuleGroup(
          builderVarName = "core",
          root = ".",
          layout = DederProject.DirLayout.SBT,
          crossScalaVersions = Seq.empty,
          jvmModule = emptyModule(
            scalaVersion = "2.13.15",
            scalacPluginDeps = Seq(betterMonadicFor, kindProjector)
          ),
          jsModule = None,
          nativeModule = None,
          hasJsModule = false,
          hasNativeModule = false,
          usesTpolecat = false,
          usesTypelevel = true
        )
      ),
      repositories = Seq.empty
    )

    val rendered = DederPklRenderer.render(build)
    assert(!rendered.contains("scalacPluginDeps"))
    val test = scalaMod(findBy("-test", renderedModules(build)))
    assertEquals(test.scalacPluginDeps.size, 2)
  }

  test("typelevel emits only plugins missing from template defaults") {
    val defaultPlugin = dep("org.typelevel", "kind-projector", "0.13.3", crossVersion = "full")
    val missingPlugin = dep("org.wartremover", "wartremover", "3.5.0", crossVersion = "full")
    val build = DederBuild(
      moduleGroups = Seq(
        ModuleGroup(
          builderVarName = "core",
          root = ".",
          layout = DederProject.DirLayout.SBT,
          crossScalaVersions = Seq.empty,
          jvmModule = emptyModule(
            scalaVersion = "2.13.15",
            scalacPluginDeps = Seq(defaultPlugin, missingPlugin)
          ),
          jsModule = None,
          nativeModule = None,
          hasJsModule = false,
          hasNativeModule = false,
          usesTpolecat = false,
          usesTypelevel = true
        )
      ),
      repositories = Seq.empty
    )

    val rendered = DederPklRenderer.render(build)
    assert(rendered.contains("org.wartremover:::wartremover:3.5.0"))
    assert(!rendered.contains("org.typelevel:::kind-projector:0.13.3"))
  }

  // ---- basePomSettings ----

  test("shared basePomSettings when multiple modules share same publish info") {
    val publish = PublishInfo("com.example", "mod1", "1.0.0",
      Some("desc"), Some("https://example.com"),
      Seq(DeveloperDef(Some("dev1"), Some("Dev One"), Some("dev1@example.com"))),
      Seq(LicenseDef("MIT", "https://opensource.org/licenses/MIT")),
      Some(ScmDef("https://github.com/eg", "scm:git:https://...", None)))
    val publish2 = publish.copy(artifactName = "mod2")
    val mod1 = emptyModule(publish = Some(publish))
    val mod2 = emptyModule(publish = Some(publish2))
    val build = DederBuild(
      Seq(
        ModuleGroup("mod1", ".", DederProject.DirLayout.SBT, Seq.empty, mod1, None, None, false, false, false, false),
        ModuleGroup("mod2", ".", DederProject.DirLayout.SBT, Seq.empty, mod2, None, None, false, false, false, false)
      ),
      Seq.empty
    )
    val rmods = renderedModules(build)
    val m1 = findModule("mod1", rmods).asInstanceOf[JavaModule]
    val m2 = findModule("mod2", rmods).asInstanceOf[JavaModule]
    assertEquals(m1.pomSettings.groupId, "com.example")
    assertEquals(m2.pomSettings.groupId, "com.example")
    assertEquals(m1.pomSettings.artifactId, "mod1")
    assertEquals(m2.pomSettings.artifactId, "mod2")
    // both share the same scm info
    assertEquals(m1.pomSettings.scm.url, "https://github.com/eg")
    assertEquals(m2.pomSettings.scm.url, "https://github.com/eg")
  }

  test("modules share the settings they start with, and keep their own ones and the order") {
    def deps(names: String*) = names.map(n => dep(s"org.example::$n:1.0.0", "org.example", n))
    val options = Seq("-deprecation", "-feature", "-unchecked", "-Werror")
    def group(name: String, module: ModuleDef) = singleModuleBuild(name, module).moduleGroups.head.copy(root = name)
    def module(scalaVersion: String, names: String*) = emptyModule(
      scalaVersion,
      scalacOptions = options,
      deps = deps(names*),
      testDeps = deps("t1", "t2", "t3", "t4") ++ deps(names.map(n => s"$n-test")*)
    )
    val build = DederBuild(
      Seq(
        group("one", module("3.3.5", "a", "b", "c")),
        group("two", module("3.3.5", "a", "b", "c", "d")),
        // has the same dependencies, but in another order
        group("three", module("3.3.5", "c", "a", "b")),
        group("none", module("3.3.5")),
        group("other", module("2.13.18", "a", "b", "c"))
      ),
      Seq.empty
    )
    val mods = renderedModules(build)
    def depsOf(id: String) = findModule(id, mods).asInstanceOf[JavaModule].deps.asScala.toSeq.map(_.split(":")(2))
    assertEquals(depsOf("one"), Seq("a", "b", "c"))
    assertEquals(depsOf("two"), Seq("a", "b", "c", "d"))
    assertEquals(depsOf("three"), Seq("c", "a", "b"))
    assertEquals(depsOf("none"), Seq.empty)
    assertEquals(depsOf("two-test"), Seq("t1", "t2", "t3", "t4", "a-test", "b-test", "c-test", "d-test"))
    for m <- mods do assertEquals(scalaMod(m).scalacOptions.asScala.toSeq, options, m.id)
    assertEquals(scalaMod(findModule("other", mods)).scalaVersion, "2.13.18")

    val text = DederPklRenderer.render(build)
    assertEquals(text.linesIterator.count(_.contains("\"-Werror\"")), 2) // in the shared template and in `other`
    assertEquals(text.linesIterator.count(_.contains("org.example::t1:1.0.0")), 1)
    // not for a few lines
    assert(!DederPklRenderer.render(build.copy(moduleGroups = build.moduleGroups.takeRight(2))).contains("commonTemplate"))
  }

  test("skipped tests are left out, unless other modules need them") {
    val skipped = emptyModule().copy(isTestSkipped = true)
    def js(m: ModuleDef) = m.copy(scalaJsVersion = Some("1.22.0"))
    assertEquals(renderedModuleIds(singleModuleBuild("app", skipped)), Seq("app"))
    assertEquals(renderedModuleIds(singleModuleBuild("app", skipped, crossScalaVersions = Seq("2.13.18", "3.3.5"))).sorted,
      Seq("app-jvm-2.13.18", "app-jvm-3.3.5"))
    assertEquals(
      renderedModuleIds(singleModuleBuild("app", emptyModule(), jsMod = Some(js(skipped)), layout = DederProject.DirLayout.SBT_CROSS_FULL)),
      Seq("app-jvm-3.3.5", "app-jvm-test-3.3.5", "app-js-3.3.5")
    )
    val user = emptyModule(testModuleDeps = Seq(ModuleDepRef("app", "main", None, isTest = true)))
    val build = DederBuild(
      singleModuleBuild("app", skipped).moduleGroups ++ singleModuleBuild("user", user).moduleGroups.map(_.copy(root = "user")),
      Seq.empty
    )
    assertEquals(renderedModuleIds(build), Seq("app", "app-test", "user", "user-test"))
  }

  test("jvmOptions of tests are only in the test module") {
    val options = Seq("-Dx=1", "--add-opens", "java.base/java.net=ALL-UNNAMED")
    val mods = renderedModules(singleModuleBuild("app", emptyModule().copy(testJvmOptions = options)))
    assertEquals(findModule("app-test", mods).asInstanceOf[JavaModule].jvmOptions.asScala.toSeq, options)
    assertEquals(findModule("app", mods).asInstanceOf[JavaModule].jvmOptions.asScala.toSeq, Seq.empty)
  }

  test("modules with shared basePomSettings keep their own description") {
    def group(name: String) = singleModuleBuild(
      name,
      emptyModule(publish =
        Some(PublishInfo("org.example", name, "1.0.0", Some(s"The $name"), Some("https://example.org"), Seq.empty, Seq.empty, None))
      )
    ).moduleGroups.head.copy(root = name)
    val build = DederBuild(Seq(group("one"), group("two")), Seq.empty)
    val mods = renderedModules(build)
    for name <- Seq("one", "two") do {
      val pom = findModule(name, mods).asInstanceOf[JavaModule].pomSettings
      assertEquals((pom.artifactId, pom.version, pom.description, pom.url), (name, "1.0.0", s"The $name", "https://example.org"))
    }
    assertEquals(DederPklRenderer.render(build).linesIterator.count(_.contains("version = \"1.0.0\"")), 1)
  }

  test("versionScheme is shared only if all modules have the same one") {
    def schemes(values: Option[String]*): (Seq[String], String) = {
      val groups = values.zipWithIndex.map { (scheme, i) =>
        val publish = PublishInfo("org.example", s"m$i", "1.0.0", None, None, Seq.empty, Seq.empty, None, scheme)
        singleModuleBuild(s"m$i", emptyModule(publish = Some(publish))).moduleGroups.head.copy(root = s"m$i")
      }
      val build = DederBuild(groups, Seq.empty)
      val mods = renderedModules(build)
      val rendered = values.indices.map { i =>
        String.valueOf(findModule(s"m$i", mods).asInstanceOf[JavaModule].pomSettings.versionScheme)
      }
      (rendered, DederPklRenderer.render(build))
    }
    val (same, samePkl) = schemes(Some("early-semver"), Some("early-semver"))
    assertEquals(same, Seq("early-semver", "early-semver"))
    assertEquals(samePkl.linesIterator.count(_.contains("versionScheme")), 1)
    assertEquals(schemes(Some("early-semver"), None, Some("strict"))._1, Seq("early-semver", "null", "strict"))
    assertEquals(schemes(Some("pvp"))._1, Seq("pvp"))
  }

  test("differing publish infos produce distinct pomSettings") {
    val publish1 = PublishInfo("com.example", "mod1", "1.0.0", None, None, Seq.empty, Seq.empty, None)
    val publish2 = PublishInfo("com.other", "mod2", "2.0.0", None, None, Seq.empty, Seq.empty, None)
    val mod1 = emptyModule(publish = Some(publish1))
    val mod2 = emptyModule(publish = Some(publish2))
    val build = DederBuild(
      Seq(
        ModuleGroup("mod1", ".", DederProject.DirLayout.SBT, Seq.empty, mod1, None, None, false, false, false, false),
        ModuleGroup("mod2", ".", DederProject.DirLayout.SBT, Seq.empty, mod2, None, None, false, false, false, false)
      ),
      Seq.empty
    )
    val rmods = renderedModules(build)
    val m1 = findModule("mod1", rmods).asInstanceOf[JavaModule]
    val m2 = findModule("mod2", rmods).asInstanceOf[JavaModule]
    assertEquals(m1.pomSettings.groupId, "com.example")
    assertEquals(m2.pomSettings.groupId, "com.other")
  }

  // ---- header format (string-based — format-sensitive) ----

  test("generates correct Pkl header with amends directive") {
    val build = singleModuleBuild()
    val result = DederPklRenderer.render(build)
    assert(result.contains("""amends "@deder/DederProject.pkl""""))
  }

  // ---- TemplateOptionsReader tests (test the reader, not the renderer) ----

  test("TemplateOptionsReader tpolecat options have correct encoding") {
    val scala3 = TemplateOptionsReader.tpolecatScalacOptions("3.3.5")
    val scala213 = TemplateOptionsReader.tpolecatScalacOptions("2.13.18")
    val scala212 = TemplateOptionsReader.tpolecatScalacOptions("2.12.20")

    assert(scala3.nonEmpty)
    assert(scala213.nonEmpty)
    assert(scala212.nonEmpty)

    for (opts <- Seq(scala3, scala213, scala212)) {
      assert(opts.contains("-encoding"), s"should contain -encoding: $opts")
      assert(opts.contains("utf8"), s"should contain utf8: $opts")
      assert(!opts.contains("-encoding:utf8"), s"should NOT contain combined -encoding:utf8: $opts")
    }

    assert(scala3.contains("-deprecation"))
    assert(scala212.contains("-deprecation"))
    assert(scala213.contains("-Xlint:deprecation"))
    assert(scala213.contains("-feature"))
  }

  test("TemplateOptionsReader typelevel options have correct encoding") {
    val scala3 = TemplateOptionsReader.typelevelScalacOptions("3.3.5")
    assert(scala3.nonEmpty)
    assert(scala3.contains("-encoding"))
    assert(scala3.contains("utf8"))
    assert(scala3.contains("-deprecation"))
  }
}
