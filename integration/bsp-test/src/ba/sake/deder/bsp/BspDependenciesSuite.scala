package ba.sake.deder.bsp

import java.util.concurrent.*
import scala.compiletime.uninitialized
import scala.jdk.CollectionConverters.*
import org.eclipse.lsp4j.jsonrpc.Launcher
import ch.epfl.scala.bsp4j.*
import ba.sake.deder.BaseIntegrationSuite

/** Dependency sources and modules must match the compile classpath, not only the module's own `deps`. */
class BspDependenciesSuite extends BaseIntegrationSuite {

  private var projectPath: os.Path = uninitialized
  private var bspProcess: os.SubProcess = uninitialized
  private var buildServer: BspServerAll = uninitialized

  private def targetId(module: String) =
    new BuildTargetIdentifier(s"${projectPath.toNIO.toUri}#$module")

  override def beforeAll(): Unit = {
    projectPath = stagedServerProject(os.RelPath("sample-projects/publish"), dirSuffix = s"bsp-${System.nanoTime()}")
    // BSP is off by default in CI
    os.write.append(projectPath / "deder.pkl", "\nbspEnabled = true\n")
    bspProcess = os.proc("java", "-jar", dederClientPath, "bsp").spawn(cwd = projectPath)
    val launcher = new Launcher.Builder[BuildServer]()
      .setInput(bspProcess.stdout)
      .setOutput(bspProcess.stdin)
      .setLocalService(CapturingBuildClient())
      .setRemoteInterface(classOf[BspServerAll])
      .create()
    buildServer = launcher.getRemoteProxy.asInstanceOf[BspServerAll]
    launcher.startListening()
    val initParams = new InitializeBuildParams(
      "test-client",
      "0.0",
      "2.0",
      projectPath.toNIO.toUri.toString,
      new BuildClientCapabilities(List("scala", "java").asJava)
    )
    buildServer.buildInitialize(initParams).get(5, TimeUnit.MINUTES)
    buildServer.onBuildInitialized()
  }

  override def afterAll(): Unit = {
    if buildServer != null then scala.util.Try(buildServer.buildShutdown().get(10, TimeUnit.SECONDS))
    if bspProcess != null then bspProcess.close()
    executeDederCommand(projectPath, "shutdown")
  }

  private def sourceJars(module: String): Set[String] = {
    val params = new DependencySourcesParams(List(targetId(module)).asJava)
    val items = buildServer.buildTargetDependencySources(params).get(2, TimeUnit.MINUTES).getItems.asScala
    items.flatMap(_.getSources.asScala).map(_.split('/').last).toSet
  }

  private def dependencyModules(module: String): Set[(String, String)] = {
    val params = new DependencyModulesParams(List(targetId(module)).asJava)
    val items = buildServer.buildTargetDependencyModules(params).get(2, TimeUnit.MINUTES).getItems.asScala
    items.flatMap(_.getModules.asScala).map(m => m.getName -> m.getVersion).toSet
  }

  // lib1 has os-lib in its deps, and os-lib itself depends on an older Scala library.
  // lib3 has no deps: it gets os-lib through lib2, which gets it from lib1.
  for module <- Seq("lib1", "lib3") do {
    test(s"dependency sources of $module have the Scala library and libraries from moduleDeps") {
      val jars = sourceJars(module)
      assert(jars.contains("os-lib_3-0.11.6-sources.jar"), jars)
      assertEquals(jars.filter(_.startsWith("scala3-library_3-")), Set("scala3-library_3-3.7.1-sources.jar"))
      assertEquals(jars.count(_.startsWith("scala-library-")), 1, jars)
    }

    test(s"dependency modules of $module have the Scala library and libraries from moduleDeps") {
      val modules = dependencyModules(module)
      assert(modules.contains("os-lib_3" -> "0.11.6"), modules)
      assertEquals(modules.filter(_._1 == "scala3-library_3"), Set("scala3-library_3" -> "3.7.1"))
      assertEquals(modules.count(_._1 == "scala-library"), 1, modules)
    }
  }

  test("dependency sources have compileOnlyDeps") {
    assertEquals(sourceJars("lib6"), Set("commons-lang3-3.17.0-sources.jar"))
  }
}
