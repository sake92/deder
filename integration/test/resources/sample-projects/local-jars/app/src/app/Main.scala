package app

// uses the local JAR directly too: it comes transitively from `common`
@main def Main(): Unit =
  println(s"common: ${common.Common.msg}, app: ${vendor.Greeter.greet()}")
