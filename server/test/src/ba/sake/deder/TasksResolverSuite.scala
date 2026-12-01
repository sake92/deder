package ba.sake.deder

import scala.jdk.CollectionConverters.*
import ba.sake.deder.config.ConfigParser
import ba.sake.deder.config.DederProject.*
import ba.sake.deder.publish.PublishTasks

class TasksResolverSuite extends munit.FunSuite {

  private val testProjectsDir = os.pwd / "server/test/resources/sample-projects"

  test("TasksResolvers sharing a TaskLockRegistry reuse the same lock per task instance (survives project reload)") {
    val projectConfig = ConfigParser(writeJson = false).parse(testProjectsDir / "multi" / "deder.pkl").toOption.get
    val tasksRegistry = TasksRegistry(CoreTasks().all)
    def compileLock(resolver: TasksResolver) =
      resolver.taskInstancesPerModule("common").find(_.task.name == "compile").get.lock

    val taskLocks = TaskLockRegistry()
    val before = TasksResolver(projectConfig, tasksRegistry, taskLocks)
    val afterReload = TasksResolver(projectConfig, tasksRegistry, taskLocks)
    assert(compileLock(before) eq compileLock(afterReload))

    val unrelated = TasksResolver(projectConfig, tasksRegistry, TaskLockRegistry())
    assert(compileLock(before) ne compileLock(unrelated))
  }

  test("TasksResolver builds correct modules and tasks graph") {
    val configParser = ConfigParser(writeJson = false)
    val parsedConfig = configParser.parse(testProjectsDir / "multi" / "deder.pkl")
    assert(parsedConfig.isRight, parsedConfig.left.get)
    val projectConfig = parsedConfig.toOption.get
    val coreTasks = CoreTasks()
    val publishTasks = PublishTasks(coreTasks)
    val tasksRegistry = TasksRegistry(coreTasks.all ++ publishTasks.all)
    val tasksResolver = TasksResolver(projectConfig, tasksRegistry)
    val modules = tasksResolver.allModules.map(_.asInstanceOf[ScalaModule])

    // test basic config
    assertEquals(modules.map(_.id).toSet, Set("common", "frontend", "backend", "uber", "uber-test"))
    assert(modules.map(_.scalaVersion).forall(_ == "3.7.1"))
    val commonModule = modules.find(_.id == "common").get
    val frontendModule = modules.find(_.id == "frontend").get
    val backendModule = modules.find(_.id == "backend").get
    val uberModule = modules.find(_.id == "uber").get
    val uberTestModule = modules.find(_.id == "uber-test").get.asInstanceOf[ScalaTestModule]
    assertEquals(commonModule.deps.asScala.toSeq, Seq("org.jsoup:jsoup:1.21.1"))
    val frontendModuleDeps: Seq[DederModule] = frontendModule.moduleDeps.asScala.toSeq
    assertEquals(frontendModuleDeps, Seq(commonModule))
    assertEquals(Option(frontendModule.mainClass), None)
    assertEquals(Option(uberModule.mainClass), Some("uber.Main"))
    assertEquals(uberTestModule.root, "uber/test")

    // test modules graph
    val modulesGraph = tasksResolver.modulesGraph
    locally {
      assertEquals(modulesGraph.vertexSet.asScala.toSet, tasksResolver.allModules.toSet)
      val expectedEdges = Set(
        (frontendModule, commonModule),
        (backendModule, commonModule),
        (uberModule, frontendModule),
        (uberModule, backendModule),
        (uberTestModule, uberModule)
      )
      val moduleEdges = modulesGraph.edgeSet.asScala
        .map(e =>
          (
            modulesGraph.getEdgeSource(e).asInstanceOf[ScalaModule],
            modulesGraph.getEdgeTarget(e).asInstanceOf[ScalaModule]
          )
        )
        .toSet
      assertEquals(moduleEdges, expectedEdges)
    }

    // test if tasks are assigned to modules correctly
    val baseTasks = Set(
      "javaHome",
      "javaVersion",
      "compileOrder",
      "shadeRulesFile",
      "jvmOptions",
      "sources",
      "allGeneratedSources",
      "allGeneratedSourceFiles",
      "allGeneratedResources",
      "scalaVersion",
      "resources",
      "repositories",
      "javacOptions",
      "scalacOptions",
      "javaSemanticdbVersion",
      "scalaSemanticdbVersion",
      "semanticdbEnabled",
      "javacAnnotationProcessorDeps",
      "scalacPluginDeps",
      "javacAnnotationProcessors",
      "scalacPlugins",
      "deps",
      "depsTree",
      "depSources",
      "dependencies",
      "allDependencies",
      "mandatoryDependencies",
      "compileOnlyDeps",
      "compileOnlyDependencies",
      "compileClasspath",
      "compilerDeps",
      "compilerJars",
      "compile",
      "runClasspath",
      "mainClass",
      "mainClasses",
      "finalMainClass",
      "manifest",
      "finalManifest",
      "jar",
      "allJars",
      "assembly",
      "assemblyDeps",
      "bspMainClasses",
      "sourcesJar",
      "javadocJar",
      "version",
      "pomSettings",
      "moduleDepsPomSettings",
      "publishArtifacts",
      "publishLocal",
      "publish",
      "fix",
      "fixCheck",
      "sourceFiles",
      "sleep",
      "scalaJsVersion",
      "scalaNativeVersion",
      "configuredScalaSemanticdbVersion"
    )
    val taskInstancesPerModule = tasksResolver.taskInstancesPerModule
    locally {
      val commonModuleTaskInstances = taskInstancesPerModule(commonModule.id)
      assertEquals(
        commonModuleTaskInstances.map(_.task.name).toSet,
        baseTasks
      )
      val uberTestModuleTasks = taskInstancesPerModule(uberTestModule.id)
      assertEquals(
        uberTestModuleTasks.map(_.task.name).toSet,
        baseTasks ++ Set("testFrameworks", "testClasses", "test", "testInMemory") -- publishTaskNames,
        "uber-test module tasks mismatch"
      )
    }

    // test tasks graph
    locally {
      val taskInstancesGraph = tasksResolver.taskInstancesGraph
      val expectedVerticesCount = taskInstancesPerModule.values.map(_.size).sum
      assertEquals(taskInstancesGraph.vertexSet.asScala.size, expectedVerticesCount)

      val taskInstanceEdgeIdsGraph = taskInstancesGraph
        .edgeSet()
        .asScala
        .map(e =>
          (
            taskInstancesGraph.getEdgeSource(e).id,
            taskInstancesGraph.getEdgeTarget(e).id
          )
        )
        .toSet
      val expectedEdges =
        scalaModuleTaskEdges("common") ++
          scalaModuleTaskEdges("frontend") ++
          scalaModuleTaskEdges("backend") ++
          scalaModuleTaskEdges("uber") ++
          scalaTestModuleTaskEdges("uber-test") ++
          transitiveScalaModuleTaskEdges("frontend", "common") ++
          transitiveScalaModuleTaskEdges("backend", "common") ++
          transitiveScalaModuleTaskEdges("uber", "frontend") ++
          transitiveScalaModuleTaskEdges("uber", "backend") ++
          transitiveScalaTestModuleTaskEdges("uber-test", "uber")
      locally {
        val diff1 = expectedEdges.diff(taskInstanceEdgeIdsGraph)
        assert(
          diff1.isEmpty,
          s"Task instance graph edges mismatch. Nonexisting edges: ${diff1
              .take(10)}${if diff1.size > 10 then "..." else ""}"
        )
        val diff2 = taskInstanceEdgeIdsGraph.diff(expectedEdges)
        assert(
          diff2.isEmpty,
          s"Task instance graph edges mismatch. Missing edges: ${diff2.take(10)}${if diff2.size > 10 then "..." else ""}"
        )
        assertEquals(taskInstanceEdgeIdsGraph, expectedEdges)
      }
    }
  }

  private val publishTaskNames = Set("publish")

  private def scalaModuleTaskEdges(moduleId: String): Set[(String, String)] =
    baseScalaModuleTaskEdges(moduleId) ++ Set(
      (s"${moduleId}.finalMainClass", s"${moduleId}.mainClasses"),
      (s"${moduleId}.finalMainClass", s"${moduleId}.mainClass"),
      (s"${moduleId}.mainClasses", s"${moduleId}.compile")
    )

  private def scalaTestModuleTaskEdges(moduleId: String): Set[(String, String)] =
    // test modules have publish=false so publish tasks are not instantiated
    scalaModuleTaskEdges(moduleId).filterNot { case (src, _) =>
      publishTaskNames.exists(n => src == s"${moduleId}.$n")
    } ++ Set(
      (s"${moduleId}.test", s"${moduleId}.runClasspath"),
      (s"${moduleId}.test", s"${moduleId}.jvmOptions"),
      (s"${moduleId}.test", s"${moduleId}.javaHome"),
      (s"${moduleId}.test", s"${moduleId}.testClasses"),
      (s"${moduleId}.testInMemory", s"${moduleId}.runClasspath"),
      (s"${moduleId}.testInMemory", s"${moduleId}.testClasses"),
      (s"${moduleId}.testClasses", s"${moduleId}.compile"),
      (s"${moduleId}.testClasses", s"${moduleId}.runClasspath"),
      (s"${moduleId}.testClasses", s"${moduleId}.testFrameworks")
    )

  // TODO too rigid, necessary??
  private def baseScalaModuleTaskEdges(moduleId: String): Set[(String, String)] =
    Set(
      (s"${moduleId}.allDependencies", s"${moduleId}.dependencies"),
      (s"${moduleId}.allJars", s"${moduleId}.jar"),
      (s"${moduleId}.assemblyDeps", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.assemblyDeps", s"${moduleId}.mandatoryDependencies"),
      (s"${moduleId}.assemblyDeps", s"${moduleId}.allDependencies"),
      (s"${moduleId}.assembly", s"${moduleId}.finalManifest"),
      (s"${moduleId}.assembly", s"${moduleId}.assemblyDeps"),
      (s"${moduleId}.assembly", s"${moduleId}.allJars"),
      (s"${moduleId}.assembly", s"${moduleId}.shadeRulesFile"),
      (s"${moduleId}.compileClasspath", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.compileClasspath", s"${moduleId}.mandatoryDependencies"),
      (s"${moduleId}.compileClasspath", s"${moduleId}.allDependencies"),
      (s"${moduleId}.compileOnlyDependencies", s"${moduleId}.compileOnlyDeps"),
      (s"${moduleId}.compileOnlyDependencies", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.compileOnlyDependencies", s"${moduleId}.scalaJsVersion"),
      (s"${moduleId}.compileOnlyDependencies", s"${moduleId}.scalaNativeVersion"),
      (s"${moduleId}.compilerDeps", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.compilerJars", s"${moduleId}.compilerDeps"),
      (s"${moduleId}.sourceFiles", s"${moduleId}.sources"),
      (s"${moduleId}.allGeneratedSourceFiles", s"${moduleId}.allGeneratedSources"),
      (s"${moduleId}.compile", s"${moduleId}.sourceFiles"),
      (s"${moduleId}.compile", s"${moduleId}.allGeneratedSourceFiles"),
      (s"${moduleId}.compile", s"${moduleId}.javaHome"),
      (s"${moduleId}.compile", s"${moduleId}.javaVersion"),
      (s"${moduleId}.compile", s"${moduleId}.javacOptions"),
      (s"${moduleId}.compile", s"${moduleId}.scalacOptions"),
      (s"${moduleId}.compile", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.compile", s"${moduleId}.compilerJars"),
      (s"${moduleId}.compile", s"${moduleId}.mandatoryDependencies"),
      (s"${moduleId}.compile", s"${moduleId}.allDependencies"),
      (s"${moduleId}.compile", s"${moduleId}.compileOnlyDependencies"),
      (s"${moduleId}.compile", s"${moduleId}.scalacPlugins"),
      (s"${moduleId}.compile", s"${moduleId}.javacAnnotationProcessors"),
      (s"${moduleId}.compile", s"${moduleId}.javaSemanticdbVersion"),
      (s"${moduleId}.compile", s"${moduleId}.scalaSemanticdbVersion"),
      (s"${moduleId}.compile", s"${moduleId}.semanticdbEnabled"),
      (s"${moduleId}.compile", s"${moduleId}.compileOrder"),
      (s"${moduleId}.dependencies", s"${moduleId}.deps"),
      (s"${moduleId}.dependencies", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.dependencies", s"${moduleId}.scalaJsVersion"),
      (s"${moduleId}.dependencies", s"${moduleId}.scalaNativeVersion"),
      (s"${moduleId}.finalManifest", s"${moduleId}.manifest"),
      (s"${moduleId}.finalManifest", s"${moduleId}.finalMainClass"),
      (s"${moduleId}.finalManifest", s"${moduleId}.pomSettings"),
      (s"${moduleId}.finalManifest", s"${moduleId}.version"),
      (s"${moduleId}.jar", s"${moduleId}.compile"),
      (s"${moduleId}.jar", s"${moduleId}.resources"),
      (s"${moduleId}.jar", s"${moduleId}.allGeneratedResources"),
      (s"${moduleId}.jar", s"${moduleId}.finalManifest"),
      (s"${moduleId}.javadocJar", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.javadocJar", s"${moduleId}.compilerDeps"),
      (s"${moduleId}.javadocJar", s"${moduleId}.compileClasspath"),
      (s"${moduleId}.javadocJar", s"${moduleId}.sources"),
      (s"${moduleId}.javadocJar", s"${moduleId}.compile"),
      (s"${moduleId}.javadocJar", s"${moduleId}.pomSettings"),
      (s"${moduleId}.javacAnnotationProcessors", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.javacAnnotationProcessors", s"${moduleId}.javacAnnotationProcessorDeps"),
      (s"${moduleId}.mandatoryDependencies", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.mandatoryDependencies", s"${moduleId}.scalaJsVersion"),
      (s"${moduleId}.mandatoryDependencies", s"${moduleId}.scalaNativeVersion"),
      (s"${moduleId}.moduleDepsPomSettings", s"${moduleId}.pomSettings"),
      (s"${moduleId}.publishArtifacts", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.publishArtifacts", s"${moduleId}.pomSettings"),
      (s"${moduleId}.publishArtifacts", s"${moduleId}.mandatoryDependencies"),
      (s"${moduleId}.publishArtifacts", s"${moduleId}.dependencies"),
      (s"${moduleId}.publishArtifacts", s"${moduleId}.moduleDepsPomSettings"),
      (s"${moduleId}.publishArtifacts", s"${moduleId}.sourcesJar"),
      (s"${moduleId}.publishArtifacts", s"${moduleId}.javadocJar"),
      (s"${moduleId}.publishArtifacts", s"${moduleId}.jar"),
      (s"${moduleId}.publishLocal", s"${moduleId}.publishArtifacts"),
      (s"${moduleId}.publish", s"${moduleId}.publishArtifacts"),
      (s"${moduleId}.runClasspath", s"${moduleId}.compile"),
      (s"${moduleId}.runClasspath", s"${moduleId}.compileClasspath"),
      (s"${moduleId}.runClasspath", s"${moduleId}.resources"),
      (s"${moduleId}.runClasspath", s"${moduleId}.allGeneratedResources"),
      (s"${moduleId}.scalaSemanticdbVersion", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.scalaSemanticdbVersion", s"${moduleId}.configuredScalaSemanticdbVersion"),
      (s"${moduleId}.scalacPlugins", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.scalacPlugins", s"${moduleId}.scalacPluginDeps"),
      (s"${moduleId}.scalacPlugins", s"${moduleId}.scalaJsVersion"),
      (s"${moduleId}.scalacPlugins", s"${moduleId}.scalaNativeVersion"),
      (s"${moduleId}.sourcesJar", s"${moduleId}.sources"),
      (s"${moduleId}.sourcesJar", s"${moduleId}.pomSettings"),
      (s"${moduleId}.fix", s"${moduleId}.sources"),
      (s"${moduleId}.fix", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.fix", s"${moduleId}.scalacOptions"),
      (s"${moduleId}.fix", s"${moduleId}.jvmOptions"),
      (s"${moduleId}.fix", s"${moduleId}.javaHome"),
      (s"${moduleId}.fix", s"${moduleId}.compile"),
      (s"${moduleId}.fix", s"${moduleId}.compileClasspath"),
      (s"${moduleId}.fixCheck", s"${moduleId}.sources"),
      (s"${moduleId}.fixCheck", s"${moduleId}.scalaVersion"),
      (s"${moduleId}.fixCheck", s"${moduleId}.scalacOptions"),
      (s"${moduleId}.fixCheck", s"${moduleId}.jvmOptions"),
      (s"${moduleId}.fixCheck", s"${moduleId}.javaHome"),
      (s"${moduleId}.fixCheck", s"${moduleId}.compile"),
      (s"${moduleId}.fixCheck", s"${moduleId}.compileClasspath"),
      (s"${moduleId}.depsTree", s"${moduleId}.allDependencies"),
      (s"${moduleId}.depSources", s"${moduleId}.dependencies")
    )

  private def transitiveScalaModuleTaskEdges(moduleId: String, dependencyModuleId: String): Set[(String, String)] =
    Set(
      (s"${moduleId}.allDependencies", s"${dependencyModuleId}.allDependencies"),
      (s"${moduleId}.compile", s"${dependencyModuleId}.compile"),
      (s"${moduleId}.runClasspath", s"${dependencyModuleId}.runClasspath"),
      (s"${moduleId}.allJars", s"${dependencyModuleId}.allJars"),
      (s"${moduleId}.moduleDepsPomSettings", s"${dependencyModuleId}.moduleDepsPomSettings"),
      (s"${moduleId}.publishLocal", s"${dependencyModuleId}.publishLocal"),
      (s"${moduleId}.publish", s"${dependencyModuleId}.publish")
    )

  private def transitiveScalaTestModuleTaskEdges(moduleId: String, dependencyModuleId: String): Set[(String, String)] =
    transitiveScalaModuleTaskEdges(moduleId, dependencyModuleId)
      .filterNot { case (src, _) =>
        publishTaskNames.exists(n => src == s"${moduleId}.$n")
      }
}
