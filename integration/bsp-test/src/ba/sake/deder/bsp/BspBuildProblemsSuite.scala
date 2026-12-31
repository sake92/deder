package ba.sake.deder.bsp

import ba.sake.deder.RepoRoot
import java.util.concurrent.*
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import ch.epfl.scala.bsp4j.*
import org.eclipse.lsp4j.jsonrpc.Launcher
import ba.sake.deder.BaseIntegrationSuite

/** Build problems (dependencies that don't resolve, config errors) reach BSP clients as diagnostics in deder.pkl. */
class BspBuildProblemsSuite extends BaseIntegrationSuite {

  test("a dependency that doesn't resolve is reported on its line in deder.pkl, and cleared once fixed") {
    withProject("bsp-build-problems-deps") { (testDir, buildServer, client) =>
      val pkl = testDir / "deder.pkl"
      val original = os.read(pkl)
      val broken = original.replace("""//"org.jsoup:jsoup:1.21.1"""", """"com.example.nope:nope-lib:1.0"""")
      assert(broken != original, "failed to add the dependency to the staged deder.pkl")
      os.write.over(pkl, broken)
      val pklUri = pkl.toNIO.toUri.toString
      val expectedLine = os.read.lines(pkl).indexWhere(_.contains("nope-lib"))

      compileUntil(buildServer, client, "common") {
        client.diagnostics.asScala.find(d => d.getTextDocument.getUri == pklUri && !d.getDiagnostics.isEmpty)
      } match {
        case None => fail(s"expected a diagnostic in deder.pkl, got: ${client.diagnostics.asScala.toSeq}")
        case Some(params) =>
          val diags = params.getDiagnostics.asScala.toSeq
          assertEquals(diags.size, 1, diags)
          val d = diags.head
          assertEquals(d.getRange.getStart.getLine.toInt, expectedLine)
          assert(d.getMessage.startsWith("Can't resolve com.example.nope:nope-lib:1.0"), d.getMessage)
          assert(d.getMessage.contains("common"), d.getMessage)
          assertEquals(d.getSeverity, DiagnosticSeverity.ERROR)
      }

      client.clear()
      os.write.over(pkl, original)
      val cleared = compileUntil(buildServer, client, "common") {
        client.diagnostics.asScala.find(d => d.getTextDocument.getUri == pklUri && d.getDiagnostics.isEmpty)
      }
      assert(cleared.isDefined, s"expected deder.pkl diagnostics to be cleared, got: ${client.diagnostics.asScala.toSeq}")
    }
  }

  test("a Pkl evaluation error is reported in deder.pkl, a syntax error is left to the Pkl language server") {
    withProject("bsp-build-problems-config") { (testDir, buildServer, client) =>
      val pkl = testDir / "deder.pkl"
      val pklUri = pkl.toNIO.toUri.toString
      val original = os.read(pkl)

      // two modules with the same id: Pkl's modulesValidation throws while evaluating
      os.write.over(pkl, original.replace("id = \"backend\"", "id = \"frontend\""))
      val reported = client.awaitDiagnostic(
        60.seconds,
        d => d.getTextDocument.getUri == pklUri && !d.getDiagnostics.isEmpty
      )
      assert(reported.isDefined, s"expected a config diagnostic, got: ${client.diagnostics.asScala.toSeq}")
      val message = reported.get.getDiagnostics.asScala.head.getMessage
      assert(message.contains("Duplicate module ids"), message)

      client.clear()
      os.write.over(pkl, original)
      val cleared = client.awaitDiagnostic(60.seconds, d => d.getTextDocument.getUri == pklUri && d.getDiagnostics.isEmpty)
      assert(cleared.isDefined, s"expected the config diagnostic to be cleared, got: ${client.diagnostics.asScala.toSeq}")

      client.clear()
      os.write.over(pkl, original.replace("modules {", "modules {{"))
      // give the reload time to happen; nothing must be published for deder.pkl
      buildServer.workspaceBuildTargets().get(5, TimeUnit.MINUTES)
      Thread.sleep(3000)
      val syntax = client.diagnostics.asScala.filter(d => d.getTextDocument.getUri == pklUri && !d.getDiagnostics.isEmpty)
      assert(syntax.isEmpty, s"expected no diagnostic for a syntax error, got: $syntax")
    }
  }

  test("a compiler error without a file is shown as a message") {
    withProject("bsp-build-problems-option") { (testDir, buildServer, client) =>
      val pkl = testDir / "deder.pkl"
      val changed = os.read(pkl).replace("id = \"common\"", "id = \"common\"\n  scalacOptions { \"-color:nope\" }")
      os.write.over(pkl, changed)
      val message = compileUntil(buildServer, client, "common") {
        client.messages.asScala.find(_.getMessage.contains("nope"))
      }
      assert(message.isDefined, s"expected the compiler's error, got: ${client.messages.asScala.toSeq}")
      assertEquals(message.get.getType, MessageType.ERROR)
      assert(message.get.getMessage.startsWith("[common] "), message.get.getMessage)
    }
  }

  test("the background compile starts after the requests of the import") {
    withProject("bsp-import-first") { (testDir, buildServer, client) =>
      val targets = buildServer.workspaceBuildTargets().get(5, TimeUnit.MINUTES).getTargets.asScala.map(_.getId).asJava
      buildServer.buildTargetSources(new SourcesParams(targets)).get(5, TimeUnit.MINUTES)
      buildServer.buildTargetScalacOptions(new ScalacOptionsParams(targets)).get(5, TimeUnit.MINUTES)
      assertEquals(client.taskStarts.asScala.toSeq, Seq.empty)
      val started = client.awaitTaskStart(60.seconds)
      assert(started.isDefined, "expected all modules to be compiled in the background")
    }
  }

  /** Compiles `moduleId` until `found` returns something: the edited deder.pkl is reloaded asynchronously. */
  private def compileUntil[T](buildServer: BspServerAll, client: CapturingBuildClient, moduleId: String)(
      found: => Option[T]
  ): Option[T] = {
    val deadline = System.currentTimeMillis() + 120.seconds.toMillis
    var result = found
    while result.isEmpty && System.currentTimeMillis() < deadline do {
      val targets = buildServer.workspaceBuildTargets().get(5, TimeUnit.MINUTES).getTargets.asScala
      val target = targets.find(_.getId.getUri.endsWith(s"#$moduleId")).map(_.getId)
      target.foreach(t => scala.util.Try(buildServer.buildTargetCompile(new CompileParams(List(t).asJava)).get(5, TimeUnit.MINUTES)))
      result = found
      if result.isEmpty then Thread.sleep(1000)
    }
    result
  }

  private def withProject(name: String)(
      testCode: (os.Path, BspServerAll, CapturingBuildClient) => Unit
  ): Unit = {
    val testDir = RepoRoot.path / "tmp" / s"$name-${System.currentTimeMillis()}"
    try {
      stageTestProject(os.RelPath("sample-projects/multi"), testDir)
      os.write.over(
        testDir / ".deder/server.properties",
        s"localPath=$dederServerPath\ntestRunnerLocalPath=$dederTestRunnerPath\nmaxConnectSeconds=300\n",
        createFolders = true
      )
      executeDederCommand(testDir, "bsp", "install")
      var bspProcess: os.SubProcess = null
      var buildServer: BspServerAll = null
      val client = CapturingBuildClient()
      try {
        bspProcess = os.proc("java", "-jar", dederClientPath, "bsp").spawn(cwd = testDir)
        val launcher = new Launcher.Builder[BuildServer]()
          .setInput(bspProcess.stdout)
          .setOutput(bspProcess.stdin)
          .setLocalService(client)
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
        buildServer.workspaceBuildTargets().get(5, TimeUnit.MINUTES)
        client.clear()
        testCode(testDir, buildServer, client)
      } finally {
        if buildServer != null then scala.util.Try(buildServer.buildShutdown().get(10, TimeUnit.SECONDS))
        if bspProcess != null then scala.util.Try(bspProcess.destroy())
      }
    } finally {
      executeDederCommand(testDir, "shutdown")
    }
  }
}
