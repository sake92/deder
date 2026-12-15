package ba.sake.deder.webdashboard.server

import java.time.{Duration, Instant}
import scala.jdk.CollectionConverters.*
import ba.sake.deder.webdashboard.DashboardConfig
import ba.sake.deder.tooling.protocol.models.{LockProgress, OutputPage, RequestState, StageProgress}
import ba.sake.deder.webdashboard.dtp.*
import ba.sake.deder.webdashboard.server.stubs.*

/** Serves the dashboard with fake data, to look at the pages without a Deder server. */
@main def dummyServer(): Unit =

  val now = Instant.now()
  val config = DashboardConfig(port = 19980, statsRefreshIntervalMs = 5000)

  // --- modules: one of each type ---
  val modules = Seq(
    ModuleInfo("java-lib", "JAVA", Seq.empty, None, None, None),
    ModuleInfo("java-lib-test", "JAVA_TEST", Seq.empty, None, None, None),
    ModuleInfo("scala-core", "SCALA", Seq("java-lib"), Some("3.9.0"), None, None),
    ModuleInfo("scala-core-test", "SCALA_TEST", Seq.empty, Some("3.9.0"), None, None),
    ModuleInfo("scala-js-app", "SCALA_JS", Seq.empty, Some("3.9.0"), Some("1.22.0"), None),
    ModuleInfo("scala-js-app-test", "SCALA_JS_TEST", Seq.empty, Some("3.9.0"), Some("1.22.0"), None),
    ModuleInfo("scala-native-app", "SCALA_NATIVE", Seq.empty, Some("3.9.0"), None, Some("0.5.10")),
    ModuleInfo("scala-native-app-test", "SCALA_NATIVE_TEST", Seq.empty, Some("3.9.0"), None, Some("0.5.10"))
  )

  val server = StubServer(
    recentHistory = Seq(
      CompletedRequest("req-100", "cli", "compile", Seq("java-lib", "scala-core"),
        now.minusSeconds(90), Duration.ofSeconds(12), true, None),
      CompletedRequest("req-099", "bsp", "test", Seq("scala-core-test"),
        now.minusSeconds(180), Duration.ofSeconds(8), false, Some("assertion failed: 2 != 3")),
      CompletedRequest("req-098", "cli", "run", Seq("scala-js-app"),
        now.minusSeconds(300), Duration.ofMillis(450), true, None)
    ),
    totalRequestsServed0 = 2042L,
    totalErrors0 = 23L,
    serverUptime0 = Duration.ofHours(3).plusMinutes(17).plusSeconds(42),
    loadedPlugins = Seq(
      LoadedPluginInfo("protobuf", Seq("protobufGenerate")),
      LoadedPluginInfo("build-info", Seq("buildInfo"))
    ),
    cancelFn = _ => true,
    allRequestStatuses = Seq(
      RequestStatus("req-101", "cli", "compile", Seq("scala-core"), now,
        RequestState.EXECUTING, None,
        Some(StageProgress(1, 3, Seq(), Seq(), Seq(), Seq("scala-core"), Seq("java-lib", "scala-js-app")))),
      RequestStatus("req-102", "bsp", "test", Seq("scala-core-test"), now.minusSeconds(3),
        RequestState.ACQUIRING_LOCKS,
        Some(LockProgress(1, 2, Some("scala-core.compile"), Some("req-101"))),
        None)
    ),
    project = ProjectView(modules),
    allTasks = Seq(
      TaskInfo("compile", "Compile Scala/Java sources", "Build", singleton = false),
      TaskInfo("test", "Run tests", "Test", singleton = false),
      TaskInfo("run", "Run main class", "Run", singleton = true)
    ),
    runFn = (task, _) => Right(s"req-$task"),
    requestFn = id => StubServer.finishedRequest(id, id.stripPrefix("req-"), success = true, Seq("scala-core")),
    outputFn = (id, from) =>
      OutputPage(next = 1, finished = true, truncated = false, entries = Seq(StubServer.outputEntry(0, s"[$id] done")).drop(from.toInt))
  )

  val dashboardService = new DashboardService(server)
  val executionLog = TaskExecutionLog(config.tasksMaxHistory)
  val taskRunner = TaskRunner(server, executionLog, config.tasksMaxConcurrent)
  val projectRoot = System.getProperty("user.dir")
  val dashboard = DashboardServer(
    config,
    new ApiRoutes(dashboardService, server, executionLog, taskRunner, projectRoot),
    new HtmlRoutes(config, dashboardService, server, executionLog, taskRunner, projectRoot)
  )
  dashboard.start()
  Runtime.getRuntime.addShutdownHook(new Thread(() => dashboard.stop()))
  println(s"Dummy server running at http://${config.host}:${config.port}")
  println("Press Ctrl+C to stop...")
