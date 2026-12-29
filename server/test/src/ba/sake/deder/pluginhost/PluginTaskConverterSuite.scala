package ba.sake.deder.pluginhost

import ba.sake.deder.tasks.*
import ba.sake.deder.*
import ba.sake.deder.core.*
import ba.sake.deder.config.ConfigParser
import ba.sake.deder.deps.DependencyResolver
import ba.sake.deder.plugin as api
import ba.sake.deder.zinc.ZincCompilersCache

class PluginTaskConverterSuite extends munit.FunSuite {

  private lazy val project = ConfigParser(writeJson = false)
    .parse(RepoRoot.path / "server/test/resources/sample-projects/multi/deder.pkl")
    .fold(error => fail(error), identity)
  private val notifications = ServerNotificationsLogger(_ => ())
  private val resolver = DependencyResolver(Seq.empty, CacheStatsRegistry())

  private val compiler = PluginCompiler(ZincCompilersCache(CacheStatsRegistry()))

  private def taskConverter(pluginId: String = "test") = PluginTaskConverter(pluginId, compiler)

  private def withProject(testCode: os.Path => Unit): Unit = {
    val root = os.temp.dir()
    try ProjectContext.run(ProjectContext(root)) { testCode(root) }
    finally os.remove.all(root)
  }

  private def execute(
      task: Task[?, ?, ?],
      deps: Seq[TaskResult[?]],
      transitiveResults: Seq[Seq[TaskResult[?]]] = Seq.empty
  ): (Any, Boolean) = {
    val (res, _, fromCache) = task.executeUnsafe(
      project,
      project.modules.get(0),
      deps,
      transitiveResults,
      Seq.empty,
      Seq.empty,
      false,
      notifications,
      resolver
    )
    (res.value, fromCache)
  }

  private def result[T](value: T, hash: String): TaskResult[T] = TaskResult(value, "", hash)

  test("dependency results are converted to API types, in dependsOn order") {
    withProject { root =>
      val internalPaths = TaskBuilder.make[Seq[DederPath]]("paths").build(_ => Seq.empty)
      val pathsRef = CoreTaskRef(internalPaths, PluginApiConversions.paths)
      val count = api.TaskBuilder[Int]("count").build(_ => 0)
      val task = api.TaskBuilder[String]("summary")
        .dependsOn(pathsRef)
        .dependsOn(count)
        .build { ctx =>
          val (paths, n) = ctx.depResults
          s"${paths.map(_.relativeTo(ctx.projectRoot)).mkString(",")}:${n + 1}"
        }
      val converter = taskConverter()
      val internal = converter.convert(task)

      assertEquals(internal.taskDeps.productIterator.toSeq, Seq(internalPaths, converter.convert(count)))
      val deps = Seq(result(Seq(DederPath("a"), DederPath("b/c")), "h1"), result(41, "h2"))
      assertEquals(execute(internal, deps)._1, "a,b/c:42")
    }
  }

  test("a single dependency destructures with Tuple1") {
    withProject { _ =>
      val greeting = api.TaskBuilder[String]("greeting").build(_ => "hi")
      val task = api.TaskBuilder[String]("shout")
        .dependsOn(greeting)
        .build { ctx =>
          val Tuple1(text) = ctx.depResults
          text.toUpperCase
        }
      val internal = taskConverter().convert(task)
      assertEquals(execute(internal, Seq(result("hi", "h")))._1, "HI")
    }
  }

  test("a task shared by two tasks is converted once") {
    val shared = api.TaskBuilder[String]("shared").build(_ => "x")
    val a = api.TaskBuilder[String]("a").dependsOn(shared).build(_ => "a")
    val b = api.TaskBuilder[String]("b").dependsOn(shared).build(_ => "b")
    val converter = taskConverter()
    val (internalA, internalB) = (converter.convert(a), converter.convert(b))
    assert(internalA.taskDeps.productIterator.next().asInstanceOf[AnyRef] eq internalB.taskDeps.productIterator.next().asInstanceOf[AnyRef])
  }

  test("generators return a directory, seen as a project path internally and as os.Path by dependents") {
    withProject { root =>
      val generator = api.TaskBuilder
        .sourceGenerator("gen")
        .withCategory("Gen")
        .build(ctx => ctx.out)
      val user = api.TaskBuilder[String]("user")
        .dependsOn(generator)
        .build { ctx =>
          val Tuple1(dir) = ctx.depResults
          dir.relativeTo(ctx.projectRoot).toString
        }
      val converter = taskConverter()
      val internalGenerator = converter.convert(generator)

      assertEquals(internalGenerator.kind, TaskKind.SourceGenerator)
      assertEquals(internalGenerator.category, "Gen")
      val generated = execute(internalGenerator, Seq.empty)._1
      assertEquals(generated, DederPath(root / ".deder/out" / project.modules.get(0).id / "gen"))
      assertEquals(execute(converter.convert(user), Seq(result(generated, "h")))._1, s".deder/out/${project.modules.get(0).id}/gen")
    }
  }

  test("source files tasks become watched source tasks") {
    withProject { root =>
      val sources = api.TaskBuilder
        .sourceFiles("protos")
        .withSupportedModuleTypes(Set(project.modules.get(0).`type`))
        .build(ctx => Seq(ctx.projectRoot / "a.proto"))
      val internal = taskConverter().convert(sources)

      assert(internal.isInstanceOf[SourceFilesTask], internal)
      assertEquals(internal.supportedModuleTypes, Set(project.modules.get(0).`type`))
      assertEquals(execute(internal, Seq.empty)._1, Seq(DederPath("a.proto")))
    }
  }

  test("config value tasks become watched config tasks") {
    withProject { _ =>
      val moduleType = project.modules.get(0).`type`
      val config = api.TaskBuilder
        .configValue[String]("myConfig")
        .withSupportedModuleTypes(Set(moduleType))
        .withDescription("My config")
        .withCategory("Mine")
        .build(ctx => s"config of ${ctx.module.id}")
      val internal = taskConverter().convert(config)

      assert(internal.isInstanceOf[ConfigValueTask[?]], internal)
      assertEquals(internal.featureTags, Seq(FeatureTag.ConfigAware))
      assertEquals(internal.supportedModuleTypes, Set(moduleType))
      assertEquals((internal.description, internal.category), ("My config", "Mine"))
      val value = execute(internal, Seq.empty)._1
      assertEquals(value, s"config of ${project.modules.get(0).id}")
      // the value is shown when the task is run directly
      val summary = MultiModuleResults(Map("m" -> value), Seq.empty, 0L)
      val plainText = internal.summarizable.plainTextW.asInstanceOf[PlainTextWritable[Any]].write(summary)
      assert(plainText.contains(value.toString), plainText)
    }
  }

  test("a config value task with dependencies does not compile") {
    val errors = compileErrors(
      """api.TaskBuilder.configValue[String]("c").dependsOn(api.TaskBuilder[String]("x").build(_ => ""))"""
    )
    assert(errors.contains("dependsOn is not a member of"), errors)
  }

  test("cached tasks reuse their result while dependency results are unchanged") {
    withProject { _ =>
      var executions = 0
      val input = api.TaskBuilder[String]("input").build(_ => "in")
      val task = api.TaskBuilder[String]("cached")
        .dependsOn(input)
        .buildCached { ctx =>
          executions += 1
          ctx.depResults.head + executions
        }
      val internal = taskConverter().convert(task)

      assert(internal.isInstanceOf[CachedTask[?, ?, ?]], internal)
      assertEquals(execute(internal, Seq(result("in", "h1"))), ("in1", false))
      assertEquals(execute(internal, Seq(result("in", "h1"))), ("in1", true))
      assertEquals(execute(internal, Seq(result("in", "h2"))), ("in2", false))
    }
  }

  test("a blank task name is rejected when building") {
    intercept[IllegalArgumentException](api.TaskBuilder[String](" ").build(_ => ""))
  }

  test("a cached task without dependencies does not compile") {
    val errors = compileErrors("""api.TaskBuilder[String]("lonely").buildCached(_ => "")""")
    assert(errors.contains("A cached task needs at least one dependency: call dependsOn before buildCached"), errors)
    val withDep = compileErrors(
      """api.TaskBuilder[String]("ok").dependsOn(api.TaskBuilder[String]("x").build(_ => "")).buildCached(_ => "")"""
    )
    assertEquals(withDep, "")
  }

  test("a source files task with dependencies does not compile") {
    val errors = compileErrors(
      """api.TaskBuilder.sourceFiles("files").dependsOn(api.TaskBuilder[String]("x").build(_ => ""))"""
    )
    assert(errors.contains("dependsOn is not a member of"), errors)
  }

  test("depending on a task that is neither built-in nor built by a plugin is rejected") {
    val foreign = new api.TaskRef[String] { def name: String = "foreign" }
    val task = api.TaskBuilder[String]("t").dependsOn(foreign).build(_ => "")
    val error = intercept[IllegalArgumentException](taskConverter("my-plugin").convert(task))
    assert(error.getMessage.contains("'foreign'"), error.getMessage)
    assert(error.getMessage.contains("my-plugin"), error.getMessage)
  }

  test("transitive tasks get the results of the same task in module dependencies, typed") {
    withProject { _ =>
      val task = api.TaskBuilder[Seq[String]]("collect")
        .withTransitive(true)
        .build { ctx =>
          val upstream: Seq[Seq[Seq[String]]] = ctx.transitiveResults
          Seq(ctx.module.id) ++ upstream.flatten.flatten
        }
      val internal = taskConverter().convert(task)

      assert(internal.transitive, internal)
      val upstream = Seq(Seq(result(Seq("a"), "h1"), result(Seq("b"), "h2")), Seq(result(Seq("c"), "h3")))
      assertEquals(execute(internal, Seq.empty, upstream)._1, Seq(project.modules.get(0).id, "a", "b", "c"))
    }
  }

  test("tasks are not transitive by default") {
    val internal = taskConverter().convert(api.TaskBuilder[String]("t").build(_ => ""))
    assert(!internal.transitive, internal)
    assertEquals(compileErrors("""api.TaskBuilder[String]("t").build(ctx => ctx.transitiveResults.flatten.mkString)"""), "")
  }

  test("discovered tests and test results convert between API and internal types") {
    import ba.sake.deder.testing.*
    val discovered = Seq(
      DiscoveredFrameworkTests(
        "munit",
        "munit.Framework",
        Seq(DiscoveredFrameworkTest("a.ASuite", JsonableFingerprint.Subclass("munit.Suite", false, true)))
      )
    )
    val apiTests = PluginApiConversions.toApi(discovered)
    assertEquals(apiTests.suiteNames, Seq("a.ASuite"))
    assert(!apiTests.isEmpty)
    val suite = api.DiscoveredSuite("a.ASuite", api.TestFingerprint.subclass("munit.Suite", false, true))
    assertEquals(apiTests.frameworks, Seq(api.DiscoveredFramework("munit", "munit.Framework", Seq(suite))))
    assertEquals(
      PluginApiConversions.toApi(JsonableFingerprint.Annotated("org.junit.Test", false)),
      api.TestFingerprint.annotated("org.junit.Test", false)
    )
    assertEquals(PluginApiConversions.fromApi(apiTests), discovered)

    val results = PluginApiConversions.toApi(DederTestResults(5, 3, 1, 1, 0, 1234L, Seq("a.ASuite.fails")))
    assertEquals(results, api.TestResults(5, 3, 1, 1, 0, 1234L, Seq("a.ASuite.fails")))
    assert(!results.success)
  }

  test("a compile result converts to the API type, with positions that start at 1") {
    withProject { root =>
      def diagnostic(line: Int, char: Int, severity: CompileSeverity) =
        CompileDiagnostic(CompileRange(line, char, line, char + 1), severity, "msg", None)
      val internal = CompileResult(
        DederPath("out/classes"),
        errors = 0,
        warnings = 1,
        sourceCount = 2,
        diagnostics = List(
          FileDiagnostics(DederPath("src/Clean.scala"), Nil),
          FileDiagnostics(
            DederPath("src/A.scala"),
            List(diagnostic(2, 10, CompileSeverity.Warning), diagnostic(0, 0, CompileSeverity.Hint))
          )
        )
      )
      val file = Some(root / "src/A.scala")
      val warning = api.CompileDiagnostic("warning", "msg").withFile(file).withPosition(Some(3), Some(11), None)
      val hint = api.CompileDiagnostic("info", "msg").withFile(file).withPosition(Some(1), Some(1), None)
      val result = PluginApiConversions.toApi(internal)
      assertEquals(result, api.CompileResult(root / "out/classes", Seq(warning, hint)))
      assertEquals(result.warnings, Seq(warning))
      assert(result.success)
    }
  }

  test("API data types are equal when their class and all fields are") {
    val path = os.pwd / "out"
    assertEquals(api.JsLinkOutput(path), api.JsLinkOutput(path))
    assertEquals(api.JsLinkOutput(path).hashCode, api.JsLinkOutput(path).hashCode)
    assertNotEquals[Any, Any](api.JsLinkOutput(path), api.NativeLinkOutput(path))
    val request = api.SubprocessRequest(Seq("ls"))
    assertNotEquals(request.withEnvVars(Map("TOKEN" -> "secret")), request)
    assert(!request.withEnvVars(Map("TOKEN" -> "secret")).toString.contains("secret"))
  }

  test("dependencies round-trip between API and internal types") {
    val dep = api.Dependency("org.example::lib:1.0,exclude=org.other%other", "3.9.0").withPlatform(Some("sjs1"))
    val internal = PluginApiConversions.fromApi(dep)
    assertEquals(internal.scalaParameters.platform, Some("sjs1"))
    assertEquals(PluginApiConversions.toApi(internal), dep)
  }
}
