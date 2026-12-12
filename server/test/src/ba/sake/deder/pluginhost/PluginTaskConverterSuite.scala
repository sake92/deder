package ba.sake.deder.pluginhost

import ba.sake.deder.*
import ba.sake.deder.config.ConfigParser
import ba.sake.deder.deps.DependencyResolver
import ba.sake.deder.plugin as api

class PluginTaskConverterSuite extends munit.FunSuite {

  private lazy val project = ConfigParser(writeJson = false)
    .parse(os.pwd / "server/test/resources/sample-projects/multi/deder.pkl")
    .fold(error => fail(error), identity)
  private val notifications = ServerNotificationsLogger(_ => ())
  private val resolver = DependencyResolver(Seq.empty, CacheStatsRegistry())

  private def withProject(testCode: os.Path => Unit): Unit = {
    val root = os.temp.dir()
    try ProjectContext.run(ProjectContext(root)) { testCode(root) }
    finally os.remove.all(root)
  }

  private def execute(task: Task[?, ?, ?], deps: Seq[TaskResult[?]]): (Any, Boolean) = {
    val (res, _, fromCache) = task.executeUnsafe(
      project,
      project.modules.get(0),
      deps,
      Seq.empty,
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
      val converter = PluginTaskConverter("test")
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
      val internal = PluginTaskConverter("test").convert(task)
      assertEquals(execute(internal, Seq(result("hi", "h")))._1, "HI")
    }
  }

  test("a task shared by two tasks is converted once") {
    val shared = api.TaskBuilder[String]("shared").build(_ => "x")
    val a = api.TaskBuilder[String]("a").dependsOn(shared).build(_ => "a")
    val b = api.TaskBuilder[String]("b").dependsOn(shared).build(_ => "b")
    val converter = PluginTaskConverter("test")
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
      val converter = PluginTaskConverter("test")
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
      val internal = PluginTaskConverter("test").convert(sources)

      assert(internal.isInstanceOf[SourceFilesTask], internal)
      assertEquals(internal.supportedModuleTypes, Set(project.modules.get(0).`type`))
      assertEquals(execute(internal, Seq.empty)._1, Seq(DederPath("a.proto")))
    }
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
      val internal = PluginTaskConverter("test").convert(task)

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
    val error = intercept[IllegalArgumentException](PluginTaskConverter("my-plugin").convert(task))
    assert(error.getMessage.contains("'foreign'"), error.getMessage)
    assert(error.getMessage.contains("my-plugin"), error.getMessage)
  }

  test("dependencies round-trip between API and internal types") {
    val dep = api.Dependency("org.example::lib:1.0,exclude=org.other%other", "3.9.0").withPlatform(Some("sjs1"))
    val internal = PluginApiConversions.fromApi(dep)
    assertEquals(internal.scalaParameters.platform, Some("sjs1"))
    assertEquals(PluginApiConversions.toApi(internal), dep)
  }
}
