package ba.sake.deder

import scala.jdk.CollectionConverters.*
import ba.sake.deder.coretasks.*
import ba.sake.deder.tasks.*
import ba.sake.deder.core.*
import ba.sake.deder.config.{ConfigParser, DederProject}
import ba.sake.deder.config.DederProject.*
import ba.sake.deder.publish.PublishTasks

/** Resolver mechanics are tested exactly against a tiny, test-owned task registry. The real CoreTasks graph is only
  * checked for structural invariants and a few contract edges, so adding/changing core tasks doesn't break this suite.
  */
class TasksResolverSuite extends munit.FunSuite {

  private val testProjectsDir = RepoRoot.path / "server/test/resources/sample-projects"

  // multi: common <- frontend, backend <- uber <- uber-test (SCALA_TEST)
  private lazy val multiConfig: DederProject = {
    val parsed = ConfigParser(writeJson = false).parse(testProjectsDir / "multi" / "deder.pkl")
    assert(parsed.isRight, parsed.left.toOption.getOrElse(""))
    parsed.toOption.get
  }

  private def edgeIds(resolver: TasksResolver): Set[(String, String)] = {
    val graph = resolver.taskInstancesGraph
    graph.edgeSet.asScala.map(e => (graph.getEdgeSource(e).id, graph.getEdgeTarget(e).id)).toSet
  }

  private def taskNames(resolver: TasksResolver, moduleId: String): Set[String] =
    resolver.taskInstancesPerModule(moduleId).map(_.task.name).toSet

  test("TasksResolvers sharing a TaskLockRegistry reuse the same lock per task instance (survives project reload)") {
    val tasksRegistry = TasksRegistry(CoreTasks().all)
    def compileLock(resolver: TasksResolver) =
      resolver.taskInstancesPerModule("common").find(_.task.name == "compile").get.lock

    val taskLocks = TaskLockRegistry()
    val before = TasksResolver(multiConfig, tasksRegistry, taskLocks)
    val afterReload = TasksResolver(multiConfig, tasksRegistry, taskLocks)
    assert(compileLock(before) eq compileLock(afterReload))

    val unrelated = TasksResolver(multiConfig, tasksRegistry, TaskLockRegistry())
    assert(compileLock(before) ne compileLock(unrelated))
  }

  test("a dependency on a module that is not in `modules` is named in the error") {
    val config = multiConfig.withModules(multiConfig.modules.asScala.filterNot(_.id == "uber").asJava)
    val error = intercept[DederException](TasksResolver(config, TasksRegistry(Seq.empty)))
    assertEquals(error.getMessage, "Module 'uber-test' depends on module 'uber', which is not in `modules` in deder.pkl")
  }

  test("modules and modules graph follow the config") {
    val resolver = TasksResolver(multiConfig, TasksRegistry(Seq.empty))
    val modules = resolver.allModules.map(_.asInstanceOf[ScalaModule])
    assertEquals(modules.map(_.id).toSet, Set("common", "frontend", "backend", "uber", "uber-test"))
    assert(modules.map(_.scalaVersion).forall(_ == "3.7.1"))
    val byId = modules.map(m => m.id -> m).toMap
    assertEquals(byId("common").deps.asScala.toSeq, Seq("org.jsoup:jsoup:1.21.1"))
    assertEquals(Option(byId("frontend").mainClass), None)
    assertEquals(Option(byId("uber").mainClass), Some("uber.Main"))
    assertEquals(byId("uber-test").root, "uber/test")

    val graph = resolver.modulesGraph
    assertEquals(graph.vertexSet.asScala.toSet, resolver.allModules.toSet)
    val moduleEdges = graph.edgeSet.asScala.map(e => (graph.getEdgeSource(e).id, graph.getEdgeTarget(e).id)).toSet
    assertEquals(
      moduleEdges,
      Set(
        "frontend" -> "common",
        "backend" -> "common",
        "uber" -> "frontend",
        "uber" -> "backend",
        "uber-test" -> "uber"
      )
    )
  }

  test("resolver mechanics: deps, transitive, module types, enabled") {
    val base = TaskBuilder.make[String]("base").build(_ => "")
    val derived = TaskBuilder.make[String]("derived").dependsOn(base).build(_ => "")
    val trans = TaskBuilder.make[String]("trans", transitive = true).dependsOn(base).build(_ => "")
    val testOnly = TaskBuilder
      .make[String]("testOnly", supportedModuleTypes = Set(ModuleType.SCALA_TEST))
      .dependsOn(derived)
      .build(_ => "")
    // transitive, but disabled on "common": no edges may point into a module that lacks the task
    val partialTrans = TaskBuilder
      .make[String]("partialTrans", transitive = true, enabled = { case m => m.id != "common" })
      .dependsOn(base)
      .build(_ => "")
    val resolver = TasksResolver(multiConfig, TasksRegistry(Seq(base, derived, trans, testOnly, partialTrans)))

    val all = Set("base", "derived", "trans")
    assertEquals(taskNames(resolver, "common"), all)
    assertEquals(taskNames(resolver, "frontend"), all + "partialTrans")
    assertEquals(taskNames(resolver, "uber-test"), all + "partialTrans" + "testOnly")

    val moduleIds = resolver.allModules.map(_.id)
    val nonCommon = moduleIds.filterNot(_ == "common")
    val expectedEdges =
      moduleIds.flatMap(m => Seq(s"$m.derived" -> s"$m.base", s"$m.trans" -> s"$m.base")).toSet ++
        nonCommon.map(m => s"$m.partialTrans" -> s"$m.base") ++
        Set(
          "frontend.trans" -> "common.trans",
          "backend.trans" -> "common.trans",
          "uber.trans" -> "frontend.trans",
          "uber.trans" -> "backend.trans",
          "uber-test.trans" -> "uber.trans",
          // frontend/backend -> common skipped: common has no partialTrans
          "uber.partialTrans" -> "frontend.partialTrans",
          "uber.partialTrans" -> "backend.partialTrans",
          "uber-test.partialTrans" -> "uber.partialTrans",
          "uber-test.testOnly" -> "uber-test.derived"
        )
    assertEquals(edgeIds(resolver), expectedEdges)
  }

  test("resolver fails when a task depends on a task missing in that module") {
    val testOnly = TaskBuilder
      .make[String]("testOnly", supportedModuleTypes = Set(ModuleType.SCALA_TEST))
      .build(_ => "")
    val needsTestOnly = TaskBuilder.make[String]("needsTestOnly").dependsOn(testOnly).build(_ => "")
    val resolver = TasksResolver(multiConfig, TasksRegistry(Seq(testOnly, needsTestOnly)))
    val e = intercept[DederException](resolver.taskInstancesGraph)
    // first non-test module (alphabetically) lacking testOnly
    assertEquals(e.getMessage, "Task referenced by 'backend.needsTestOnly' not found: 'backend.testOnly'")
  }

  test("core tasks graph satisfies structural invariants") {
    val coreTasks = CoreTasks()
    val resolver = TasksResolver(multiConfig, TasksRegistry(coreTasks.all ++ PublishTasks(coreTasks).all))
    val edges = edgeIds(resolver)
    val instancesById = resolver.taskInstancesPerModule.values.flatten.map(ti => ti.id -> ti).toMap
    val moduleDepIds = resolver.allModules.map(m => m.id -> m.moduleDeps.asScala.map(_.id).toSet).toMap

    assertEquals(resolver.taskInstancesGraph.vertexSet.asScala.size, instancesById.size)

    // every declared (static) dependency is an edge within the same module
    for ti <- instancesById.values; dep <- ti.task.taskDeps.toList.asInstanceOf[List[Task[?, ?, ?]]] do
      assert(edges.contains(ti.id -> s"${ti.moduleId}.${dep.name}"), s"missing edge ${ti.id} -> ${dep.name}")

    // cross-module edges only come from transitive tasks, to the same task in a module dependency
    for (from, to) <- edges do {
      val (src, dst) = (instancesById(from), instancesById(to))
      if src.moduleId != dst.moduleId then
        assert(src.task.transitive, s"non-transitive cross-module edge $from -> $to")
        assertEquals(src.task.name, dst.task.name, s"cross-module edge to a different task: $from -> $to")
        assert(moduleDepIds(src.moduleId).contains(dst.moduleId), s"edge to a non-dependency module: $from -> $to")
    }

    // transitive tasks reach the same task in every module dependency that has it
    for
      ti <- instancesById.values if ti.task.transitive
      depModuleId <- moduleDepIds(ti.moduleId)
      depId = s"$depModuleId.${ti.task.name}" if instancesById.contains(depId)
    do assert(edges.contains(ti.id -> depId), s"missing transitive edge ${ti.id} -> $depId")

    assertNoCycles(resolver)
  }

  test("core tasks: module-type and enabled filtering, plus contract edges") {
    val coreTasks = CoreTasks()
    val resolver = TasksResolver(multiConfig, TasksRegistry(coreTasks.all ++ PublishTasks(coreTasks).all))
    val testTasks = Set("testFrameworks", "testClasses", "test", "testInMemory")

    val common = taskNames(resolver, "common")
    assert(Set("compile", "jar", "assembly", "publish", "publishLocal").subsetOf(common), common)
    assert(testTasks.intersect(common).isEmpty, common)

    val uberTest = taskNames(resolver, "uber-test")
    assert(testTasks.subsetOf(uberTest), uberTest)
    assert(!uberTest.contains("publish"), "test modules have publish=false") // PublishTasks `enabled`

    val edges = edgeIds(resolver)
    val contractEdges = Set(
      "common.runClasspath" -> "common.compile",
      "common.jar" -> "common.compile",
      "uber.compile" -> "frontend.compile",
      "uber.compile" -> "backend.compile",
      "uber.runClasspath" -> "frontend.runClasspath",
      "uber-test.compile" -> "uber.compile",
      "uber-test.testClasses" -> "uber-test.compile",
      "uber-test.test" -> "uber-test.testClasses"
    )
    assert(contractEdges.subsetOf(edges), s"missing: ${contractEdges -- edges}")
  }

  private def assertNoCycles(resolver: TasksResolver): Unit = {
    val cycles = new org.jgrapht.alg.cycle.CycleDetector(resolver.taskInstancesGraph).findCycles().asScala
    assert(cycles.isEmpty, s"cycle through: ${cycles.map(_.id).take(10)}")
  }
}
