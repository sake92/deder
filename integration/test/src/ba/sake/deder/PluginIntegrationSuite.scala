package ba.sake.deder

import java.util.jar.JarFile
import scala.concurrent.duration.*
import scala.util.Using

class PluginIntegrationSuite extends BaseIntegrationSuite {

  test("deder should publish hello-plugin to ./tmp/m2 and load its typed task in consumer") {
    val tempParent = RepoRoot.path / "tmp" / s"hello-plugin-sync-${System.currentTimeMillis()}"
    val pluginPath = stageSiblingProject(tempParent, "hello-plugin")
    val consumerPath = stageSiblingProject(tempParent, "hello-plugin-consumer")

    try {
      val publishRes = executeDederCommand(pluginPath, "exec", "-m", "hello-plugin", "-t", "publishLocal")
      assert(
        publishRes.exitCode == 0,
        s"publishLocal failed: exit=${publishRes.exitCode}\nstderr=${publishRes.err.text()}\nstdout=${publishRes.out.text()}"
      )

      val localRepoDir = os.Path(sys.env("DEDER_TMP_M2_REPO"))
      val publishedDir = localRepoDir / "ba" / "sake" / "deder-hello-plugin_3" / "it-test-version"
      assert(os.exists(publishedDir), s"Published artifact directory not found at $publishedDir")
      assert(
        os.list(publishedDir).exists(_.last.endsWith(".jar")),
        s"No JAR found in $publishedDir"
      )

      val res = executeDederCommand(consumerPath, "exec", "-m", "app", "-t", "hello")
      assert(
        res.exitCode == 0,
        s"hello task failed: exit=${res.exitCode}\nstderr=${res.err.text()}\nstdout=${res.out.text()}"
      )
      val out = res.out.text() + res.err.text()
      assert(out.contains("Hello from typed config!"), s"Expected typed greeting in output, got: $out")

      val pluginsRes = executeDederCommand(consumerPath, "plugins")
      assertEquals(
        pluginsRes.exitCode,
        0,
        s"plugins failed: exit=${pluginsRes.exitCode}\nstderr=${pluginsRes.err.text()}\nstdout=${pluginsRes.out.text()}"
      )
      assert(pluginsRes.out.text().contains("hello (cachedHello, compileCopy, generatedResource, hello, helloConfig, helloDirFiles, helloFiles, helloFromDir, helloFromFile, requests)"), pluginsRes.out.text())
    } finally {
      executeDederCommand(pluginPath, "shutdown")
      executeDederCommand(consumerPath, "shutdown")
    }
  }

  test("a plugin compiles sources with Deder's compiler and gets the errors") {
    val tempParent = RepoRoot.path / "tmp" / s"hello-plugin-compile-${System.currentTimeMillis()}"
    val pluginPath = stageSiblingProject(tempParent, "hello-plugin")
    val consumerPath = stageSiblingProject(tempParent, "hello-plugin-consumer")
    def compileCopy(extraLine: String): String = {
      val res = executeDederCommand(consumerPath, "exec", "-m", "app", "-t", "compileCopy", "--", extraLine)
      val out = res.out.text() + res.err.text()
      assertEquals(res.exitCode, 0, out)
      out
    }

    try {
      val publishRes = executeDederCommand(pluginPath, "exec", "-m", "hello-plugin", "-t", "publishLocal")
      assertEquals(publishRes.exitCode, 0, publishRes.out.text() + publishRes.err.text())

      val compiled = compileCopy("class Extra")
      assert(compiled.contains("errors= classes=Extra.class"), compiled)

      val broken = compileCopy("class Extra extends Missing")
      assert(broken.contains("errors=Main.scala:7 classes="), broken)
      assert(!broken.contains("COMPILE FAILED"), broken)
    } finally {
      executeDederCommand(pluginPath, "shutdown")
      executeDederCommand(consumerPath, "shutdown")
    }
  }

  test("a plugin uses the TaskContext requests and sees compile warnings") {
    val tempParent = RepoRoot.path / "tmp" / s"hello-plugin-requests-${System.currentTimeMillis()}"
    val pluginPath = stageSiblingProject(tempParent, "hello-plugin")
    val consumerPath = stageSiblingProject(tempParent, "hello-plugin-consumer")
    try {
      val publishRes = executeDederCommand(pluginPath, "exec", "-m", "hello-plugin", "-t", "publishLocal")
      assertEquals(publishRes.exitCode, 0, publishRes.out.text() + publishRes.err.text())

      val selector = "OptionSuite#gets the JVM option of the plugin"
      val res = executeDederCommand(consumerPath, "exec", "-m", "app-test", "-t", "requests", "--", selector)
      val out = res.out.text() + res.err.text()
      assertEquals(res.exitCode, 0, out)
      assert(out.contains("passed=1 failed=0 jars=jsoup-1.21.1.jar warnings=OptionSuite.scala:7:18"), out)
      assert(out.contains("JDK_JAVA_OPTIONS: -Dhello.env=set"), out)
    } finally {
      executeDederCommand(pluginPath, "shutdown")
      executeDederCommand(consumerPath, "shutdown")
    }
  }

  test("exec fails when a plugin task name clashes with a built-in task, project still loads") {
    val tempParent = RepoRoot.path / "tmp" / s"hello-plugin-clash-${System.currentTimeMillis()}"
    val pluginPath = stageSiblingProject(tempParent, "hello-plugin")
    val consumerPath = stageSiblingProject(tempParent, "hello-plugin-consumer")
    // Separate artifactId so this broken plugin never overwrites the shared deder-hello-plugin artifact.
    def rewrite(file: os.Path, from: String, to: String): Unit = {
      val text = os.read(file)
      assert(text.contains(from), s"'$from' not found in $file")
      os.write.over(file, text.replace(from, to))
    }
    rewrite(pluginPath / "deder.pkl", "\"deder-hello-plugin\"", "\"deder-hello-plugin-clash\"")
    rewrite(pluginPath / "resources/HelloPluginModule.pkl", "deder-hello-plugin:", "deder-hello-plugin-clash:")
    rewrite(
      pluginPath / "src/ba/sake/deder/hello/HelloPluginImpl.scala",
      "TaskBuilder[String](\"hello\")",
      "TaskBuilder[String](\"compile\")"
    )

    try {
      val publishRes = executeDederCommand(pluginPath, "exec", "-m", "hello-plugin", "-t", "publishLocal")
      assert(
        publishRes.exitCode == 0,
        s"publishLocal failed: exit=${publishRes.exitCode}\nstderr=${publishRes.err.text()}\nstdout=${publishRes.out.text()}"
      )

      val clashError = "conflicting task names: task 'compile' clashes with a built-in task"
      val pluginsRes = executeDederCommand(consumerPath, "plugins")
      assert(
        pluginsRes.out.text().contains(s"hello (error: $clashError)"),
        s"stdout=${pluginsRes.out.text()}\nstderr=${pluginsRes.err.text()}"
      )

      val compileRes = executeDederCommand(consumerPath, "exec", "-m", "app", "-t", "compile")
      val compileOut = compileRes.out.text() + compileRes.err.text()
      assertEquals(compileRes.exitCode, 1, compileOut)
      assert(compileOut.contains(s"Plugin 'hello' not loaded: $clashError (see 'deder plugins')"), compileOut)
    } finally {
      executeDederCommand(pluginPath, "shutdown")
      executeDederCommand(consumerPath, "shutdown")
    }
  }

  test("exec fails when plugin deps don't resolve, and works when they do, without a config change") {
    val tempParent = RepoRoot.path / "tmp" / s"hello-plugin-bad-deps-${System.currentTimeMillis()}"
    val pluginPath = stageSiblingProject(tempParent, "hello-plugin")
    val consumerPath = stageSiblingProject(tempParent, "hello-plugin-consumer")
    def rewrite(file: os.Path): Unit = {
      val text = os.read(file)
      assert(text.contains("deder-hello-plugin"), text)
      os.write.over(file, text.replace("deder-hello-plugin", "deder-hello-plugin-late"))
    }
    // its own artifact, which isn't published yet
    rewrite(pluginPath / "deder.pkl")
    rewrite(pluginPath / "resources/HelloPluginModule.pkl")
    os.remove.all(os.Path(sys.env("DEDER_TMP_M2_REPO")) / "ba/sake/deder-hello-plugin-late_3")

    try {
      val depsError =
        "failed to resolve plugin deps: Error downloading ba.sake:deder-hello-plugin-late_3:it-test-version"
      val pluginsRes = executeDederCommand(consumerPath, "plugins")
      assert(
        pluginsRes.out.text().contains(s"hello (error: $depsError)"),
        s"stdout=${pluginsRes.out.text()}\nstderr=${pluginsRes.err.text()}"
      )
      assertEquals(executeDederCommand(consumerPath, "modules").exitCode, 0)

      // "hello" is a task of the plugin: the error must be about the plugin, not about an unknown task
      for args <- Seq(Seq("-t", "compile"), Seq("-t", "hello"), Seq("-t", "compile", "--watch")) do {
        val res = executeDederCommand(consumerPath, Seq("exec") ++ args*)
        val out = res.out.text() + res.err.text()
        assertEquals(res.exitCode, 1, out)
        assert(out.contains(s"Plugin 'hello' not loaded: $depsError (see 'deder plugins')"), out)
      }
      assert(!os.exists(consumerPath / ".deder/out/app/compile"), "compile was run")

      val publishRes = executeDederCommand(pluginPath, "exec", "-m", "hello-plugin", "-t", "publishLocal")
      assertEquals(publishRes.exitCode, 0, publishRes.out.text() + publishRes.err.text())
      val helloRes = executeDederCommand(consumerPath, "exec", "-t", "hello")
      assertEquals(helloRes.exitCode, 0, helloRes.out.text() + helloRes.err.text())
    } finally {
      executeDederCommand(pluginPath, "shutdown")
      executeDederCommand(consumerPath, "shutdown")
    }
  }

  test("a running watch shows a plugin error and continues when the plugin loads again") {
    val tempParent = RepoRoot.path / "tmp" / s"hello-plugin-watch-${System.currentTimeMillis()}"
    val pluginPath = stageSiblingProject(tempParent, "hello-plugin")
    val consumerPath = stageSiblingProject(tempParent, "hello-plugin-consumer")
    val dederPkl = consumerPath / "deder.pkl"
    val original = os.read(dederPkl)
    val watchOut = consumerPath / "watch.txt"
    def awaitOutput(what: String)(condition: String => Boolean): Unit = {
      val deadline = System.currentTimeMillis() + 60_000
      def out = if os.exists(watchOut) then os.read(watchOut) else ""
      while !condition(out) && System.currentTimeMillis() < deadline do Thread.sleep(200)
      assert(condition(out), s"$what:\n$out")
    }

    try {
      val publishRes = executeDederCommand(pluginPath, "exec", "-m", "hello-plugin", "-t", "publishLocal")
      assertEquals(publishRes.exitCode, 0, publishRes.out.text() + publishRes.err.text())

      val watch = os
        .proc("java", "-jar", dederClientPath, "exec", "-t", "hello", "--watch")
        .spawn(cwd = consumerPath, stdout = watchOut, mergeErrIntoOut = true)
      try {
        awaitOutput("watch didn't start")(_.contains("in watch mode"))
        val broken = original.replace("new HPM.HelloPlugin {", "new HPM.HelloPlugin {\n    deps = new Listing { \"ba.sake::nope:9.9.9\" }")
        assert(broken != original)
        os.write.over(dederPkl, broken)
        awaitOutput("no plugin error")(_.contains("Plugin 'hello' not loaded"))
        assert(watch.isAlive(), "the watch ended")

        os.write.over(dederPkl, original.replace("Hello from typed config!", "Hello again!"))
        awaitOutput("the watch didn't continue")(_.contains("Hello again!"))
      } finally watch.destroy()
    } finally {
      executeDederCommand(pluginPath, "shutdown")
      executeDederCommand(consumerPath, "shutdown")
    }
  }

  test("plugins are reloaded on every deder.pkl change") {
    val tempParent = RepoRoot.path / "tmp" / s"full-reload-${System.currentTimeMillis()}"
    val pluginPath = stageSiblingProject(tempParent, "hello-plugin")
    val consumerPath = stageSiblingProject(tempParent, "hello-plugin-consumer")

    try {
      // Publish the plugin
      val publishRes = executeDederCommand(pluginPath, "exec", "-m", "hello-plugin", "-t", "publishLocal")
      assert(
        publishRes.exitCode == 0,
        s"publishLocal failed: exit=${publishRes.exitCode}\nstderr=${publishRes.err.text()}\nstdout=${publishRes.out.text()}"
      )

      // First run: plugin should load fresh and work
      val res1 = executeDederCommand(consumerPath, "exec", "-m", "app", "-t", "hello")
      assert(
        res1.exitCode == 0,
        s"first hello task failed: exit=${res1.exitCode}\nstderr=${res1.err.text()}\nstdout=${res1.out.text()}"
      )
      val out1 = res1.out.text() + res1.err.text()
      assert(out1.contains("Hello from typed config!"), s"Expected typed greeting, got: $out1")

      // Touch deder.pkl to trigger server reload (no actual content change)
      val dederPkl = consumerPath / "deder.pkl"
      os.write.append(dederPkl, "\n")
      Thread.sleep(2000) // give file watcher time to detect and reload

      // Second run: plugin should still work after full reload
      val res2 = executeDederCommand(consumerPath, "exec", "-m", "app", "-t", "hello")
      assert(
        res2.exitCode == 0,
        s"second hello task after reload failed: exit=${res2.exitCode}\nstderr=${res2.err.text()}\nstdout=${res2.out.text()}"
      )
      val out2 = res2.out.text() + res2.err.text()
      assert(out2.contains("Hello from typed config!"), s"Expected typed greeting after reload, got: $out2")
    } finally {
      executeDederCommand(pluginPath, "shutdown")
      executeDederCommand(consumerPath, "shutdown")
    }
  }

  test("plugin-generated resources are packaged and invalidate JARs and assemblies") {
    val tempParent = RepoRoot.path / "tmp" / s"generated-resource-packaging-${System.currentTimeMillis()}"
    val pluginPath = stageSiblingProject(tempParent, "hello-plugin")
    val consumerPath = stageSiblingProject(tempParent, "hello-plugin-consumer")
    val expectedInitial = "hello from generated resource\n"
    val expectedUpdated = "updated generated resource\n"

    try {
      val publishRes = executeDederCommand(pluginPath, "exec", "-m", "hello-plugin", "-t", "publishLocal")
      assert(
        publishRes.exitCode == 0,
        s"publishLocal failed: exit=${publishRes.exitCode}\nstderr=${publishRes.err.text()}\nstdout=${publishRes.out.text()}"
      )

      def packagedResource(jar: os.Path): String =
        Using.resource(new JarFile(jar.toIO)) { jarFile =>
          val entry = jarFile.getJarEntry("plugin-generated-resource.txt")
          assert(entry != null, s"generated resource missing from $jar")
          Using.resource(jarFile.getInputStream(entry)) { stream =>
            String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
          }
        }

      def runPackaged(jar: os.Path): String =
        os.proc("java", "-jar", jar.toString).call(cwd = consumerPath, stderr = os.Pipe).out.text()

      val jarRes = executeDederCommand(consumerPath, "exec", "-m", "app", "-t", "jar")
      assert(jarRes.exitCode == 0, s"jar failed: ${jarRes.err.text()}\n${jarRes.out.text()}")
      val jarPath = consumerPath / ".deder/out/app/jar/app.jar"
      assertEquals(packagedResource(jarPath), expectedInitial)

      val assemblyRes = executeDederCommand(consumerPath, "exec", "-m", "app", "-t", "assembly")
      assert(assemblyRes.exitCode == 0, s"assembly failed: ${assemblyRes.err.text()}\n${assemblyRes.out.text()}")
      val assemblyPath = consumerPath / ".deder/out/app/assembly/out.jar"
      assertEquals(runPackaged(assemblyPath), expectedInitial)

      os.write.over(consumerPath / "generated-resource.txt", expectedUpdated)

      val updatedJarRes = executeDederCommand(consumerPath, "exec", "-m", "app", "-t", "jar")
      assert(updatedJarRes.exitCode == 0, s"updated jar failed: ${updatedJarRes.err.text()}\n${updatedJarRes.out.text()}")
      assertEquals(packagedResource(jarPath), expectedUpdated)

      val updatedAssemblyRes = executeDederCommand(consumerPath, "exec", "-m", "app", "-t", "assembly")
      assert(
        updatedAssemblyRes.exitCode == 0,
        s"updated assembly failed: ${updatedAssemblyRes.err.text()}\n${updatedAssemblyRes.out.text()}"
      )
      assertEquals(runPackaged(assemblyPath), expectedUpdated)
    } finally {
      executeDederCommand(pluginPath, "shutdown")
      executeDederCommand(consumerPath, "shutdown")
    }
  }
}
