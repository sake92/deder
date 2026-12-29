package ba.sake.deder.deps

import ba.sake.deder.core.{ServerNotification, ServerNotificationsLogger}

class DederCoursierLoggerSuite extends munit.FunSuite {

  test("download progress is logged at most once per interval per URL") {
    var now = 0L
    val messages = Seq.newBuilder[String]
    val logger = DederCoursierLogger(
      ServerNotificationsLogger {
        case l: ServerNotification.Log => messages += l.message
        case _                         => ()
      },
      progressIntervalNanos = 1000L,
      nowNanos = () => now
    )
    logger.starting("u")
    logger.length("u", 100L, 0L, false)
    (1 to 50).foreach { i => now += 10L; logger.progress("u", i.toLong) } // within the interval since start: none
    now += 1000L; logger.progress("u", 80L) // after the interval: one line
    now += 10L; logger.progress("u", 90L) // within the interval again: none
    logger.done("u", true)

    assertEquals(
      messages.result(),
      Seq("Download started: u", "Downloading u ... (80%)", "Download completed: u")
    )
  }
}
