package ba.sake.deder

import ba.sake.deder.core.*

class LoggingUtilsSuite extends munit.FunSuite {

  test("plain date pattern gets a server. prefix and .log extension") {
    assertEquals(LoggingUtils.patternWithLogDir("%d{yyyy-MM-dd-HH}"), ".deder/logs/server.%d{yyyy-MM-dd-HH}.log")
    assertEquals(
      LoggingUtils.patternWithLogDir(".deder/logs/%d{yyyy-MM-dd}"),
      ".deder/logs/server.%d{yyyy-MM-dd}.log"
    )
  }

  test("pattern that already names a file is kept, only placed under .deder/logs/") {
    assertEquals(LoggingUtils.patternWithLogDir("app-%d{yyyy-MM-dd}.log"), ".deder/logs/app-%d{yyyy-MM-dd}.log")
    assertEquals(LoggingUtils.patternWithLogDir("srv-%d{yyyy-MM-dd}.log.gz"), ".deder/logs/srv-%d{yyyy-MM-dd}.log.gz")
    assertEquals(
      LoggingUtils.patternWithLogDir(".deder/logs/x-%d{yyyy-MM-dd}.log"),
      ".deder/logs/x-%d{yyyy-MM-dd}.log"
    )
  }

  test("only the file name part is wrapped when the pattern has subdirectories") {
    assertEquals(LoggingUtils.patternWithLogDir("archive/%d{yyyy-MM}"), ".deder/logs/archive/server.%d{yyyy-MM}.log")
  }
}
