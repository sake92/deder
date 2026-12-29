package ba.sake.deder

import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*
import ba.sake.deder.publish.PublishTasks
import ba.sake.deder.graalvm.GraalVmNativeImageTasks
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.metrics.SdkMeterProvider

/** What `deder exec` records in the request history, which the dashboards and the Tooling Protocol show. */
class CliRequestRecordingSuite extends munit.FunSuite {

  private val projectDir = RepoRoot.path / "server/test/resources/sample-projects/multi"

  private def withState(test: (DederProjectState, DederProjectInternalsImpl) => Unit): Unit = {
    val sdk = OpenTelemetrySdk.builder().setMeterProvider(SdkMeterProvider.builder().build()).build()
    val internals = DederProjectInternalsImpl(sdk.getMeter("test"), CacheStatsRegistry())
    val coreTasks = CoreTasks()
    ProjectContext.run(ProjectContext(projectDir)) {
      val state = DederProjectState(
        coreTasks,
        RunTasks(coreTasks),
        PublishTasks(coreTasks),
        scalajs.ScalaJsTasks(coreTasks),
        scalanative.ScalaNativeTasks(coreTasks),
        GraalVmNativeImageTasks(coreTasks),
        TasksRegistry(coreTasks.all),
        Int.MaxValue,
        0,
        0L,
        () => (),
        configFile = projectDir / "deder.pkl",
        internals = internals
      )
      test(state, internals)
    }
  }

  private def executeCLI(
      state: DederProjectState,
      modules: Seq[String],
      task: String,
      watch: Boolean = false
  ): Seq[ServerNotification] = {
    val notifications = ConcurrentLinkedQueue[ServerNotification]()
    state.executeCLI(
      modules,
      task,
      args = Seq.empty,
      ServerNotificationsLogger(n => notifications.add(n)),
      startWatch = watch,
      exitOnEnd = !watch,
      watch = watch
    )
    notifications.asScala.toSeq
  }

  private def finishes(notifications: Seq[ServerNotification]) =
    notifications.collect { case f: ServerNotification.RequestFinished => f }

  for (watch <- Seq(false, true)) {
    test(s"an unknown task fails the request once and is not recorded (watch = $watch)") {
      withState { (state, internals) =>
        val notifications = executeCLI(state, Seq("common"), "nosuchtask", watch)
        assertEquals(finishes(notifications), Seq(ServerNotification.RequestFinished(success = false)))
        assert(
          notifications.exists {
            case l: ServerNotification.Log => l.message.contains("No 'nosuchtask' tasks found")
            case _                         => false
          },
          s"missing error message in $notifications"
        )
        assertEquals(internals.recentHistory, Seq.empty)
      }
    }
  }

  test("unknown modules fail the request once and are not recorded") {
    withState { (state, internals) =>
      val notifications = executeCLI(state, Seq("nosuchmodule"), "scalaVersion")
      assertEquals(finishes(notifications), Seq(ServerNotification.RequestFinished(success = false)))
      assertEquals(internals.recentHistory, Seq.empty)
    }
  }

  test("a request records how long each module's task took") {
    withState { (state, internals) =>
      val notifications = executeCLI(state, Seq("common", "backend"), "scalaVersion")
      assertEquals(finishes(notifications), Seq(ServerNotification.RequestFinished(success = true)))
      val Seq(request) = internals.recentHistory
      assert(request.success, s"request failed: $request")
      assertEquals(request.outcomes.map(_.moduleId).sorted, Seq("backend", "common"))
      assert(request.outcomes.forall(_.durationMillis.isDefined), s"missing durations: ${request.outcomes}")
    }
  }
}
