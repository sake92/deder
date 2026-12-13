package ba.sake.deder.tooling

import ba.sake.tupson.{*, given}
import ba.sake.deder.{ServerNotification, ServerNotificationsLogger}

class RequestOutputsSuite extends munit.FunSuite {

  private def texts(page: RequestOutputs.Page): Seq[String] =
    page.entries.map(_.toJson()).map { json =>
      json.parseJson[Json] match {
        case Json.Obj(fields) => fields.get("text").collect { case Json.Str(t) => t }.getOrElse(json)
        case other            => other.toJson()
      }
    }

  test("entries are read by offset") {
    val outputs = RequestOutputs(maxFinishedRequests = 5, maxEntries = 100)
    (1 to 3).foreach(i => outputs.append("r1", ServerNotification.Output(s"line $i")))
    val first = outputs.read("r1", 0).get
    assertEquals(texts(first), Seq("line 1", "line 2", "line 3"))
    assertEquals(first.next, 3L)
    assert(!first.finished)

    outputs.append("r1", ServerNotification.Output("line 4"))
    outputs.finish("r1")
    val second = outputs.read("r1", first.next).get
    assertEquals(texts(second), Seq("line 4"))
    assert(second.finished)
    assert(!second.truncated)
  }

  test("only the newest entries of a request are kept") {
    val outputs = RequestOutputs(maxFinishedRequests = 5, maxEntries = 2)
    (1 to 5).foreach(i => outputs.append("r1", ServerNotification.Output(s"line $i")))
    val page = outputs.read("r1", 0).get
    assertEquals(texts(page), Seq("line 4", "line 5"))
    assertEquals(page.next, 5L)
    assert(page.truncated)
    assert(!outputs.read("r1", 3).get.truncated)
  }

  test("only the most recent finished requests keep their output") {
    val outputs = RequestOutputs(maxFinishedRequests = 2, maxEntries = 100)
    Seq("a", "b", "c").foreach { id =>
      outputs.append(id, ServerNotification.Output(id))
      outputs.finish(id)
    }
    assertEquals(outputs.read("a", 0), None)
    assert(outputs.read("b", 0).isDefined)
    assert(outputs.read("c", 0).isDefined)
  }

  test("requests in flight are never evicted") {
    val outputs = RequestOutputs(maxFinishedRequests = 0, maxEntries = 100)
    outputs.append("live", ServerNotification.Output("x"))
    outputs.append("done", ServerNotification.Output("y"))
    outputs.finish("done")
    assert(outputs.read("live", 0).isDefined)
    assertEquals(outputs.read("done", 0), None)
  }

  test("capturing forwards to the original logger, and re-capturing moves to the new request id") {
    val outputs = RequestOutputs(maxFinishedRequests = 5, maxEntries = 100)
    var received = Seq.empty[ServerNotification]
    val original = ServerNotificationsLogger(n => received = received :+ n)
    val first = outputs.capture("r1", original)
    first.add(ServerNotification.Output("one"))
    // e.g. a watch re-run reusing the logger under a new request id
    val rerun = outputs.capture("r2", first)
    rerun.add(ServerNotification.Output("two"))

    assertEquals(received, Seq(ServerNotification.Output("one"), ServerNotification.Output("two")))
    assertEquals(texts(outputs.read("r1", 0).get), Seq("one"))
    assertEquals(texts(outputs.read("r2", 0).get), Seq("two"))
    assert(outputs.capture("r2", rerun) eq rerun)
  }

  test("entries leave out absent fields") {
    val entry = RequestOutputs.toEntry(ServerNotification.logInfo("hello"), seq = 7).get.toJson()
    assert(entry.contains(""""seq":7"""), entry)
    assert(entry.contains(""""kind":"log""""), entry)
    assert(entry.contains(""""level":"INFO""""), entry)
    assert(!entry.contains("moduleId"), entry)
    assert(!entry.contains("null"), entry)
  }
}
