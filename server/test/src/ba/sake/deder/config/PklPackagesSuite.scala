package ba.sake.deder.config

import munit.FunSuite

class PklPackagesSuite extends FunSuite {

  private val configPklProject = LocalConfigPackage.pklProject

  private def remoteConfig(version: String) =
    s""""package://pkg.pkl-lang.org/github.com/sake92/deder/config@${version.takeWhile(_ != '.')}": {
       |  "type": "remote",
       |  "uri": "projectpackage://pkg.pkl-lang.org/github.com/sake92/deder/config@$version",
       |  "checksums": { "sha256": "abc" }
       |}""".stripMargin

  private def withDepsFile(entries: String*)(test: os.Path => Unit): Unit = {
    val dir = LocalConfigPackage.tempProjectDir()
    try {
      os.write(dir / "PklProject.deps.json", s"""{"schemaVersion": 1, "resolvedDependencies": {${entries.mkString(",")}}}""")
      test(dir)
    } finally os.remove.all(dir)
  }

  test("check: a release server with another resolved Deder config version asks for a restart") {
    withDepsFile(remoteConfig("0.28.0")) { dir =>
      val messages = PklProjectChecks.check(dir, Some("0.27.0"))
      assertEquals(messages.size, 1)
      val message = messages.head
      assert(message.contains("This Deder server is version 0.27.0"), message)
      assert(message.contains("resolved Deder config 0.28.0"), message)
      // the resolved version is newer than the server: maybe a plugin needs it
      assert(message.contains("a plugin needs a newer Deder"), message)
    }
  }

  test("check: an older resolved version doesn't blame plugins") {
    withDepsFile(remoteConfig("0.26.5")) { dir =>
      val message = PklProjectChecks.check(dir, Some("v0.27.0")).head
      assert(message.contains("resolved Deder config 0.26.5"), message)
      assert(!message.contains("plugin"), message)
    }
  }

  test("check: matching versions, release candidates, and servers without a package") {
    withDepsFile(remoteConfig("0.27.0")) { dir =>
      assertEquals(PklProjectChecks.check(dir, Some("0.27.0")), Seq.empty)
      assertEquals(PklProjectChecks.check(dir, Some("v0.27.0")), Seq.empty)
      // early-access, snapshot and local builds have no package of their own
      assertEquals(PklProjectChecks.check(dir, Some("0.27.1-SNAPSHOT")), Seq.empty)
      assertEquals(PklProjectChecks.check(dir, Some("local-build")), Seq.empty)
      assertEquals(PklProjectChecks.check(dir, None), Seq.empty)
    }
    withDepsFile(remoteConfig("1.0.0-rc.2")) { dir =>
      assertEquals(PklProjectChecks.check(dir, Some("1.0.0-rc.2")), Seq.empty)
      val message = PklProjectChecks.check(dir, Some("1.0.0-rc.1")).head
      assert(message.contains("resolved Deder config 1.0.0-rc.2"), message)
    }
  }

  test("check: a local Deder config dependency skips the version check") {
    val local =
      s""""package://pkg.pkl-lang.org/github.com/sake92/deder/config@0": {
         |  "type": "local",
         |  "uri": "projectpackage://pkg.pkl-lang.org/github.com/sake92/deder/config@0.27.0",
         |  "path": "../deder/config/resources/ba/sake/deder/config"
         |}""".stripMargin
    withDepsFile(local) { dir =>
      assertEquals(PklProjectChecks.check(dir, Some("0.26.0")), Seq.empty)
    }
  }

  test("check: several major versions of Deder config name the problem") {
    withDepsFile(remoteConfig("0.27.0"), remoteConfig("1.0.0")) { dir =>
      val message = PklProjectChecks.check(dir, Some("0.27.0")).head
      assert(message.contains("several major versions of Deder config: 0.27.0, 1.0.0"), message)
      assert(message.contains("A plugin was built for another major version of Deder"), message)
    }
  }

  test("check: no lock file, no problems") {
    val dir = LocalConfigPackage.tempProjectDir()
    try assertEquals(PklProjectChecks.check(dir, Some("0.27.0")), Seq.empty)
    finally os.remove.all(dir)
  }

  test("parseHttpRewrites") {
    assertEquals(PklEvaluators.parseHttpRewrites(""), Seq.empty)
    val rewrites = PklEvaluators.parseHttpRewrites(
      "https://sake92.github.io/=http://127.0.0.1:8000/, https://example.com/=https://mirror.example.com/x/"
    )
    assertEquals(
      rewrites.map((from, to) => (from.toString, to.toString)),
      Seq(
        "https://sake92.github.io/" -> "http://127.0.0.1:8000/",
        "https://example.com/" -> "https://mirror.example.com/x/"
      )
    )
    intercept[IllegalArgumentException](PklEvaluators.parseHttpRewrites("https://sake92.github.io/"))
  }

  test("a project with a PklProject resolves its dependencies, and keeps an up-to-date lock file") {
    val dir = LocalConfigPackage.tempProjectDir()
    try {
      os.write(
        dir / "PklProject",
        s"""amends "pkl:Project"
           |
           |dependencies {
           |  ["deder"] = import("${configPklProject.toNIO.toUri}")
           |}
           |""".stripMargin
      )
      os.write(
        dir / "deder.pkl",
        """amends "@deder/DederProject.pkl"
          |
          |modules {
          |  new JavaModule { id = "app"; root = "app" }
          |}
          |""".stripMargin
      )
      val parsed = new ConfigParser(writeJson = false).parse(dir / "deder.pkl")
      assert(parsed.isRight, parsed)
      val depsFile = dir / "PklProject.deps.json"
      assert(os.exists(depsFile))
      assert(PklProjectChecks.resolved(depsFile).exists(r => r.path == PklProjectChecks.ConfigPackagePath && r.local))

      // nothing changed: the lock file is not written again
      val lockContent = os.read(depsFile)
      val lockMtime = os.mtime(depsFile)
      Thread.sleep(10)
      assert(new ConfigParser(writeJson = false).parse(dir / "deder.pkl").isRight)
      assertEquals(os.read(depsFile), lockContent)
      assertEquals(os.mtime(depsFile), lockMtime)

      // a deleted lock file is resolved again
      os.remove(depsFile)
      assert(new ConfigParser(writeJson = false).parse(dir / "deder.pkl").isRight)
      assertEquals(os.read(depsFile), lockContent)
    } finally os.remove.all(dir)
  }

  test("deder.pkl that uses @deder without a PklProject explains what is missing") {
    val dir = LocalConfigPackage.tempProjectDir()
    try {
      os.write(dir / "deder.pkl", """amends "@deder/DederProject.pkl"""")
      val parsed = new ConfigParser(writeJson = false).parse(dir / "deder.pkl")
      assert(parsed.isLeft, parsed)
      assert(parsed.left.toOption.get.contains("PklProject"), parsed)
    } finally os.remove.all(dir)
  }

  test("PluginConfigEvaluator evaluates config against a plugin schema that imports @deder") {
    val dir = LocalConfigPackage.tempProjectDir()
    try {
      os.write(
        dir / "pkl/PklProject",
        s"""amends "pkl:Project"
           |
           |dependencies {
           |  ["deder"] = import("${configPklProject.toNIO.toUri}")
           |}
           |""".stripMargin,
        createFolders = true
      )
      os.write(
        dir / "pkl/MyPlugin.pkl",
        """module com.example.MyPlugin
          |
          |import "@deder/DederPlugins.pkl" as P
          |
          |class MyPlugin extends P.DederPlugin {
          |  id = "my-plugin"
          |  deps { "com.example::my-plugin:1.0.0" }
          |}
          |
          |greeting: String = "Hello"
          |""".stripMargin
      )
      val config = ba.sake.deder.plugin.PluginConfigEvaluator
        .evaluate(dir / "pkl/MyPlugin.pkl", """greeting = "Hi"""", classOf[org.pkl.core.PObject])
      assertEquals(config.getProperty("greeting"), "Hi")
      // the missing lock file was resolved
      assert(os.exists(dir / "pkl/PklProject.deps.json"))
    } finally os.remove.all(dir)
  }
}
