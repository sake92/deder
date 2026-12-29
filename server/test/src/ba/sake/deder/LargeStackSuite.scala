package ba.sake.deder

import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean
import ba.sake.deder.core.*

class LargeStackSuite extends munit.FunSuite {

  private def depth(n: Int): Int = if n == 0 then 0 else 1 + depth(n - 1)

  test("runs recursion that overflows a small virtual-thread stack") {
    // 200k frames is far beyond a 1MB stack, fine with 64MB
    val result = LargeStack.run("large-stack-test")(depth(200_000))
    assertEquals(result, 200_000)
  }

  test("propagates fork-locals") {
    val project = ProjectContext(os.temp.dir())
    val request = RequestContext(requestId = "large-stack-req")
    val (seenProject, seenRequest) =
      ProjectContext.current.unsupervisedWhere(Some(project)) {
        RequestContext.current.unsupervisedWhere(request) {
          LargeStack.run("large-stack-test") {
            (ProjectContext.current.get(), RequestContext.current.get().requestId)
          }
        }
      }
    assertEquals(seenProject, Some(project))
    assertEquals(seenRequest, "large-stack-req")
  }

  test("rethrows exceptions from the worker") {
    intercept[IllegalStateException](LargeStack.run("large-stack-test")(throw IllegalStateException("boom")))
  }

  test("interrupting the caller interrupts the worker and waits for it") {
    val started = new CountDownLatch(1)
    val workerInterrupted = new AtomicBoolean(false)
    val callerInterrupted = new AtomicBoolean(false)
    val caller = Thread.ofVirtual().start { () =>
      try
        LargeStack.run("large-stack-test") {
          started.countDown()
          try Thread.sleep(60_000)
          catch case _: InterruptedException => workerInterrupted.set(true)
        }
      catch case _: InterruptedException => callerInterrupted.set(true)
    }
    assert(started.await(10, TimeUnit.SECONDS))
    caller.interrupt()
    caller.join(10_000)
    assert(!caller.isAlive)
    assert(workerInterrupted.get(), "worker should be interrupted")
    assert(callerInterrupted.get(), "caller should observe the interruption")
  }
}
