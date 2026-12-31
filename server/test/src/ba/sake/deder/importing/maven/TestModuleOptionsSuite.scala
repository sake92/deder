package ba.sake.deder.importing.maven

import munit.FunSuite

class TestModuleOptionsSuite extends FunSuite {

  test("options for the project's Java module are changed for the classpath") {
    assertEquals(
      TestModuleOptions.forClasspath(
        Seq(
          "-Xmx1g",
          "--add-opens=java.base/java.lang=my.app",
          "--add-opens",
          "java.base/java.util=my.app,java.sql",
          "--add-opens=my.app/my.app.internal=org.junit.platform.commons",
          "--add-reads",
          "my.app=ALL-UNNAMED",
          "--add-modules=java.sql,my.app",
          "-Dlast=1"
        )
      ),
      Seq(
        "-Xmx1g",
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "--add-opens",
        "java.base/java.util=ALL-UNNAMED,java.sql",
        "--add-modules=java.sql",
        "-Dlast=1"
      )
    )
  }

  test("other options stay the same") {
    val options = Seq("--add-opens", "java.base/java.lang=ALL-UNNAMED", "--add-modules=ALL-SYSTEM", "--enable-preview")
    assertEquals(TestModuleOptions.forClasspath(options), options)
  }
}
