package ba.sake.deder

import ba.sake.deder.coretasks.*
import ba.sake.deder.tasks.*
import ba.sake.deder.config.ConfigParser
import ba.sake.deder.config.DederProject.*

class ExecutionPlannerSuite extends munit.FunSuite {

  private val testProjectsDir = RepoRoot.path / "server/test/resources/sample-projects"

  val tasksRegistry = TasksRegistry(CoreTasks().all)

  test("ExecutionPlanner builds correct execution plan") {
    val configParser = ConfigParser(writeJson = false)
    val parsedConfig = configParser.parse(testProjectsDir / "multi/deder.pkl")
    val projectConfig = parsedConfig.toOption.get
    val tasksResolver = TasksResolver(projectConfig, tasksRegistry)
    val executionPlanner = ExecutionPlanner(tasksResolver.taskInstancesGraph, tasksResolver.taskInstancesPerModule)
    val modules = tasksResolver.allModules.map(_.asInstanceOf[ScalaModule])
    val commonModule = modules.find(_.id == "common").get
    val frontendModule = modules.find(_.id == "frontend").get
    val backendModule = modules.find(_.id == "backend").get
    val uberModule = modules.find(_.id == "uber").get
    val uberTestModule = modules.find(_.id == "uber-test").get.asInstanceOf[ScalaTestModule]
    locally {
      val stages = executionPlanner.getExecStages(commonModule.id, "compileClasspath")
      val stageTaskIds = stages.map(stage => stage.map(_.id).toSet)
      assertEquals(
        stageTaskIds,
        Seq(
          Set("common.deps", "common.boms", "common.moduleLibrary", "common.forcedCoordinates", "common.jars", "common.scalaJsVersion", "common.scalaNativeVersion", "common.scalaVersion"),
          Set("common.dependencies", "common.mandatoryDependencies", "common.moduleLibraries", "common.allLocalJars"),
          Set("common.allDependencies"),
          Set("common.dependencyJars"),
          Set("common.compileClasspath")
        ),
        "common compileClasspath stages mismatch"
      )
    }
    locally {
      val stages = executionPlanner.getExecStages(commonModule.id, "compile")
      val stageTaskIds = stages.map(stage => stage.map(_.id).toSet)
      assertEquals(
        stageTaskIds,
        Seq(
          Set(
            "common.compileOnlyDeps",
            "common.deps",
            "common.boms",
            "common.moduleLibrary",
            "common.forcedCoordinates",
            "common.jars",
            "common.javaHome",
            "common.javaVersion",
            "common.compileOrder",
            "common.javacAnnotationProcessorDeps",
            "common.javacAnnotationProcessorModules",
            "common.javacOptions",
            "common.scalaVersion",
            "common.scalacOptions",
            "common.scalacPluginDeps",
            "common.scalacPluginModules",
            "common.sources",
            "common.multiReleaseVersions",
            "common.multiReleaseSources",
            "common.javaSemanticdbVersion",
            "common.semanticdbEnabled",
            "common.allGeneratedSources",
            "common.configuredScalaSemanticdbVersion",
            "common.scalaJsVersion",
            "common.scalaNativeVersion"
          ),
          Set(
            "common.mandatoryDependencies",
            "common.moduleLibraries",
            "common.allLocalJars",
            "common.compilerDeps",
            "common.dependencies",
            "common.javacAnnotationProcessorJars",
            "common.scalacPluginJars",
            "common.sourceFiles",
            "common.scalaSemanticdbVersion",
            "common.compileOnlyDependencies",
            "common.allGeneratedSourceFiles"
          ),
          Set(
            "common.allDependencies",
            "common.compileOnlyJars",
            "common.compilerJars",
            "common.javacAnnotationProcessors",
            "common.scalacPlugins"
          ),
          Set("common.dependencyJars"),
          Set("common.compile")
        ),
        "common compile stages mismatch"
      )
    }
  }

  test("ExecutionPlanner returns correct tasks for getAffectingSourceFileTasks") {
    val configParser = ConfigParser(writeJson = false)
    val parsedConfig = configParser.parse(testProjectsDir / "multi" / "deder.pkl")
    val projectConfig = parsedConfig.toOption.get
    val tasksResolver = TasksResolver(projectConfig, tasksRegistry)
    val executionPlanner = ExecutionPlanner(tasksResolver.taskInstancesGraph, tasksResolver.taskInstancesPerModule)
    val modules = tasksResolver.allModules.map(_.asInstanceOf[ScalaModule])
    val uberModule = modules.find(_.id == "uber").get
    locally {
      val affectingSourceFileTasks = executionPlanner.getAffectingSourceFileTasks(uberModule.id, "compile")
      val taskIds = affectingSourceFileTasks.map(_.id).toSet
      assertEquals(
        taskIds,
        Set(
          "common.sources",
          "frontend.sources",
          "backend.sources",
          "uber.sources",
          "common.multiReleaseSources",
          "frontend.multiReleaseSources",
          "backend.multiReleaseSources",
          "uber.multiReleaseSources",
          // local JARs are watched too
          "common.jars",
          "frontend.jars",
          "backend.jars",
          "uber.jars"
        )
      )
    }
  }

  test("getTaskInstances returns Left for non-existent module") {
    val configParser = ConfigParser(writeJson = false)
    val parsedConfig = configParser.parse(testProjectsDir / "multi" / "deder.pkl")
    val projectConfig = parsedConfig.toOption.get
    val tasksResolver = TasksResolver(projectConfig, tasksRegistry)
    val executionPlanner = ExecutionPlanner(tasksResolver.taskInstancesGraph, tasksResolver.taskInstancesPerModule)
    val result = executionPlanner.getTaskInstances(Seq("nonexistent"), "compile")
    assert(result.isLeft)
  }

  test("getTaskInstances returns Left with recommendations for non-existent task on existing module") {
    val configParser = ConfigParser(writeJson = false)
    val parsedConfig = configParser.parse(testProjectsDir / "multi" / "deder.pkl")
    val projectConfig = parsedConfig.toOption.get
    val tasksResolver = TasksResolver(projectConfig, tasksRegistry)
    val executionPlanner = ExecutionPlanner(tasksResolver.taskInstancesGraph, tasksResolver.taskInstancesPerModule)
    val typo = executionPlanner.getTaskInstances(Seq("common"), "compil")
    assert(typo.isLeft)
    assert(typo.left.getOrElse(Seq.empty).contains("compile"), typo)
    // nothing close: no misleading recommendations
    assertEquals(executionPlanner.getTaskInstances(Seq("common"), "nonexistentTask"), Left(Seq.empty))
  }

  test("ExecutionPlanner returns correct tasks for getAffectingConfigValueTasks") {
    val configParser = ConfigParser(writeJson = false)
    val parsedConfig = configParser.parse(testProjectsDir / "multi" / "deder.pkl")
    val projectConfig = parsedConfig.toOption.get
    val tasksResolver = TasksResolver(projectConfig, tasksRegistry)
    val executionPlanner = ExecutionPlanner(tasksResolver.taskInstancesGraph, tasksResolver.taskInstancesPerModule)
    val modules = tasksResolver.allModules.map(_.asInstanceOf[ScalaModule])
    val uberModule = modules.find(_.id == "uber").get
    locally {
      val affectingConfigValueTasks = executionPlanner.getAffectingConfigValueTasks(uberModule.id, "compile")
      val taskIds = affectingConfigValueTasks.map(_.id).toSet
      assertEquals(
        taskIds,
        Set(
          "backend.deps",
          "backend.boms",
          "backend.moduleLibrary",
          "backend.forcedCoordinates",
          "backend.javaHome",
          "backend.javaVersion",
          "backend.compileOrder",
          "backend.multiReleaseVersions",
          "backend.javacAnnotationProcessorDeps",
          "backend.javacOptions",
          "backend.scalacOptions",
          "backend.scalacPluginDeps",
          "backend.scalaVersion",
          "backend.javaSemanticdbVersion",
          "backend.compileOnlyDeps",
          "backend.semanticdbEnabled",
          "common.deps",
          "common.boms",
          "common.moduleLibrary",
          "common.forcedCoordinates",
          "common.javaHome",
          "common.javaVersion",
          "common.compileOrder",
          "common.multiReleaseVersions",
          "common.javacAnnotationProcessorDeps",
          "common.javacOptions",
          "common.scalacOptions",
          "common.scalacPluginDeps",
          "common.scalaVersion",
          "common.javaSemanticdbVersion",
          "common.compileOnlyDeps",
          "common.semanticdbEnabled",
          "frontend.deps",
          "frontend.boms",
          "frontend.moduleLibrary",
          "frontend.forcedCoordinates",
          "frontend.javaHome",
          "frontend.javaVersion",
          "frontend.compileOrder",
          "frontend.multiReleaseVersions",
          "frontend.javacAnnotationProcessorDeps",
          "frontend.javacOptions",
          "frontend.scalacOptions",
          "frontend.scalacPluginDeps",
          "frontend.scalaVersion",
          "frontend.javaSemanticdbVersion",
          "frontend.semanticdbEnabled",
          "frontend.compileOnlyDeps",
          "uber.deps",
          "uber.boms",
          "uber.moduleLibrary",
          "uber.forcedCoordinates",
          "uber.javaHome",
          "uber.javaVersion",
          "uber.compileOrder",
          "uber.multiReleaseVersions",
          "uber.javacAnnotationProcessorDeps",
          "uber.javacOptions",
          "uber.scalacOptions",
          "uber.scalacPluginDeps",
          "uber.scalaVersion",
          "uber.javaSemanticdbVersion",
          "uber.semanticdbEnabled",
          "uber.compileOnlyDeps",
          "common.configuredScalaSemanticdbVersion",
          "common.scalaJsVersion",
          "common.scalaNativeVersion",
          "frontend.configuredScalaSemanticdbVersion",
          "frontend.scalaJsVersion",
          "frontend.scalaNativeVersion",
          "backend.configuredScalaSemanticdbVersion",
          "backend.scalaJsVersion",
          "backend.scalaNativeVersion",
          "uber.configuredScalaSemanticdbVersion",
          "uber.scalaJsVersion",
          "uber.scalaNativeVersion"
        )
      )
    }
  }

}
