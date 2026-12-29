package ba.sake.deder.bsp

import ba.sake.deder.RepoRoot
import java.util.concurrent.*
import scala.compiletime.uninitialized
import scala.jdk.CollectionConverters.*
import scala.util.Try
import ch.epfl.scala.bsp4j.*
import org.eclipse.lsp4j.jsonrpc.Launcher
import ba.sake.deder.BaseIntegrationSuite

/** What IDEs send for "run this main class", "run this test" and "stop". */
class BspRunTestCancelSuite extends BaseIntegrationSuite {

  private var testDir: os.Path = uninitialized
  private var bspProcess: os.SubProcess = uninitialized
  private var server: BspServerAll = uninitialized
  private val client = CapturingBuildClient()

  private def targetId(module: String) = BuildTargetIdentifier(s"${testDir.toNIO.toUri}#$module")

  override def beforeAll(): Unit = {
    testDir = RepoRoot.path / "tmp" / s"bsp-run-test-cancel-${System.currentTimeMillis()}"
    stageTestProject(os.RelPath("sample-projects/multi"), testDir)
    os.write(
      testDir / "uber/src/Other.scala",
      """package uber
        |@main def other(arg: String): Unit = {
        |  println(s"other $arg ${sys.props("my.prop")} ${sys.env("MY_VAR")} pid=${ProcessHandle.current().pid()}")
        |  Thread.sleep(120000)
        |}
        |""".stripMargin
    )
    for name <- Seq("One", "Two") do
      os.write(
        testDir / "uber/test/src/uber" / s"${name}Suite.scala",
        s"""package uber
           |class ${name}Suite extends munit.FunSuite {
           |  for t <- Seq("a", "b") do test(t) {
           |    java.nio.file.Files.writeString(java.nio.file.Path.of("${testDir}/ran-$name-" + t), "")
           |  }
           |}
           |""".stripMargin
      )
    os.write.over(
      testDir / ".deder/server.properties",
      s"localPath=$dederServerPath\ntestRunnerLocalPath=$dederTestRunnerPath\nmaxConnectSeconds=300\n",
      createFolders = true
    )
    bspProcess = os.proc("java", "-jar", dederClientPath, "bsp").spawn(cwd = testDir)
    val launcher = new Launcher.Builder[BuildServer]()
      .setInput(bspProcess.stdout)
      .setOutput(bspProcess.stdin)
      .setLocalService(client)
      .setRemoteInterface(classOf[BspServerAll])
      .create()
    server = launcher.getRemoteProxy.asInstanceOf[BspServerAll]
    launcher.startListening()
    val capabilities = BuildClientCapabilities(List("scala", "java").asJava)
    server
      .buildInitialize(InitializeBuildParams("test-client", "0.0", "2.0", testDir.toNIO.toUri.toString, capabilities))
      .get(5, TimeUnit.MINUTES)
    server.onBuildInitialized()
  }

  override def afterAll(): Unit = {
    if server != null then Try(server.buildShutdown().get(10, TimeUnit.SECONDS))
    if bspProcess != null then bspProcess.close()
    executeDederCommand(testDir, "shutdown")
  }

  private def ranTests(kind: String, data: Object): Set[String] = {
    val params = TestParams(List(targetId("uber-test")).asJava)
    params.setOriginId(s"test-$kind")
    params.setDataKind(kind)
    params.setData(data)
    assertEquals(server.buildTargetTest(params).get(5, TimeUnit.MINUTES).getStatusCode, StatusCode.OK)
    val markers = os.list(testDir).filter(_.last.startsWith("ran-"))
    markers.foreach(os.remove(_))
    markers.map(_.last.stripPrefix("ran-")).toSet
  }

  test("only the chosen tests run") {
    val item = ScalaTestClassesItem(targetId("uber-test"), List("uber.OneSuite").asJava)
    val classes = ScalaTestParams()
    classes.setTestClasses(List(item).asJava)
    assertEquals(ranTests("scala-test", classes), Set("One-a", "One-b"))

    val suite = ScalaTestSuiteSelection("uber.TwoSuite", List("b").asJava)
    val selection = ScalaTestSuites(List(suite).asJava, List.empty.asJava, List.empty.asJava)
    assertEquals(ranTests("scala-test-suites-selection", selection), Set("Two-b"))
  }

  // cancelling the future sends the JSON-RPC id of the request, like IDEs do
  test("the chosen main class runs, its output is sent, and cancelling the request stops it") {
    val main = ScalaMainClass("uber.other", List("hello").asJava, List("-Dmy.prop=p").asJava)
    val params = RunParams(targetId("uber"))
    params.setOriginId("run-other")
    params.setDataKind("scala-main-class")
    params.setData(main)
    val running = server.buildTargetRun(params)
    val output = client.awaitRunOutput("other hello p true")
    assert(output.isDefined, client.runOutput.asScala.map(_.getMessage).mkString)
    assertEquals(output.get.getOriginId, "run-other")
    val pid = output.get.getMessage.trim.split("pid=").last.toLong
    assert(ProcessHandle.of(pid).isPresent)

    running.cancel(true)
    val finish = client.awaitTaskFinish(predicate = _.getTaskId.getId.startsWith("run-"))
    assertEquals(finish.map(_.getStatus), Some(StatusCode.CANCELLED))
    assert(!ProcessHandle.of(pid).filter(_.isAlive).isPresent, "the app is still running")
  }

  test("a cancelled compile doesn't go on with the other modules, and the session stays usable") {
    val sources = (1 to 60).map { i =>
      val classes = (1 to 20).map(j => s"case class C${i}_$j(a: Int, b: List[String]) { def f = b.zipWithIndex.toMap }")
      testDir / "common/src/gen" / s"F$i.scala" -> s"package gen$i\n${classes.mkString("\n")}\n"
    }
    sources.foreach((path, text) => os.write(path, text, createFolders = true))
    client.clear()
    val params = CompileParams(List("common", "frontend", "backend", "uber").map(targetId).asJava)
    params.setOriginId("compile-cancelled")
    val compiling = server.buildTargetCompile(params)
    assert(client.awaitTaskProgress().isDefined, "the compile didn't start")
    compiling.cancel(true)
    // sent before the cancelled one has stopped
    val again = CompileParams(List(targetId("common"), targetId("uber")).asJava)
    again.setOriginId("compile-again")
    val compilingAgain = server.buildTargetCompile(again)
    val finish = client.awaitTaskFinish(predicate = f => f.getOriginId == "compile-cancelled" && f.getDataKind == null)
    assertEquals(finish.map(_.getStatus), Some(StatusCode.CANCELLED))

    val result = compilingAgain.get(5, TimeUnit.MINUTES)
    assertEquals(result.getStatusCode, StatusCode.OK)
    assertEquals(result.getOriginId, "compile-again")
    assert(client.taskFinishes.asScala.forall(_.getTaskId != null))
  }
}
