package ba.sake.deder.bsp

import ba.sake.deder.RepoRoot
import java.util.concurrent.*
import scala.jdk.CollectionConverters.*
import ch.epfl.scala.bsp4j.*
import org.eclipse.lsp4j.jsonrpc.Launcher
import ba.sake.deder.BaseIntegrationSuite

class BspConfigReloadSuite extends BaseIntegrationSuite {

  test("editing deder.pkl sends buildTarget/didChange with only the affected targets") {
    val testDir = RepoRoot.path / "tmp" / s"bsp-config-reload-${System.currentTimeMillis()}"
    try {
      stageTestProject(os.RelPath("sample-projects/multi"), testDir)
      os.write.over(
        testDir / ".deder/server.properties",
        s"localPath=$dederServerPath\ntestRunnerLocalPath=$dederTestRunnerPath\nmaxConnectSeconds=300\n",
        createFolders = true
      )
      executeDederCommand(testDir, "bsp", "install")

      withBspSession(testDir) { (buildServer, client) =>
        // make sure the project is loaded before editing the config
        buildServer.workspaceBuildTargets().get(5, TimeUnit.MINUTES)
        client.clear()

        val pkl = testDir / "deder.pkl"
        val original = os.read(pkl)
        val withExtra = original
          .replace("local const frontend =", "local const extra = (baseModule) { id = \"extra\" }\n\nlocal const frontend =")
          .replace("modules {\n  common\n", "modules {\n  common\n  extra\n")
        assert(withExtra.contains("  extra\n"), "failed to add module to staged deder.pkl")
        os.write.over(pkl, withExtra)

        val didChange = client.awaitTargetDidChange(timeout = scala.concurrent.duration.DurationInt(60).seconds)
        assert(didChange.isDefined, "expected buildTarget/didChange after editing deder.pkl")
        val changes = didChange.get.getChanges.asScala.map(c => c.getKind -> c.getTarget.getUri.split("#").last).toSeq
        // a diff, not the "everything CHANGED" fallback: unrelated modules are not reported
        assertEquals(changes, Seq(BuildTargetEventKind.CREATED -> "extra"))
      }
    } finally {
      executeDederCommand(testDir, "shutdown")
    }
  }

  private def withBspSession(testDir: os.Path)(testCode: (BspServerAll, CapturingBuildClient) => Unit): Unit = {
    var bspProcess: os.SubProcess = null
    var buildServer: BspServerAll = null
    val capturingClient = CapturingBuildClient()
    try {
      bspProcess = os.proc("java", "-jar", dederClientPath, "bsp").spawn(cwd = testDir)
      val launcher = new Launcher.Builder[BuildServer]()
        .setInput(bspProcess.stdout)
        .setOutput(bspProcess.stdin)
        .setLocalService(capturingClient)
        .setRemoteInterface(classOf[BspServerAll])
        .create()
      buildServer = launcher.getRemoteProxy.asInstanceOf[BspServerAll]
      launcher.startListening()
      val initParams = new InitializeBuildParams(
        "test-client",
        "0.0",
        "2.0",
        testDir.toNIO.toUri.toString,
        new BuildClientCapabilities(List("scala", "java").asJava)
      )
      buildServer.buildInitialize(initParams).get(5, TimeUnit.MINUTES)
      buildServer.onBuildInitialized()
      testCode(buildServer, capturingClient)
    } finally {
      if buildServer != null then scala.util.Try(buildServer.buildShutdown().get(10, TimeUnit.SECONDS))
      if bspProcess != null then scala.util.Try(bspProcess.destroy())
    }
  }
}
