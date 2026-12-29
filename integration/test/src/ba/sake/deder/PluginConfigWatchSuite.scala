package ba.sake.deder

class PluginConfigWatchSuite extends BaseIntegrationSuite {

  test("a watched task runs again when only the plugin config it depends on changes") {
    withConsumer { consumerPath =>
      val dederPkl = consumerPath / "deder.pkl"
      val original = os.read(dederPkl)
      withWatch(consumerPath, "cachedHello") { watch =>
        watch.awaitOutput("Cached: Hello from typed config!")
        watch.awaitOutput("in watch mode")
        os.write.over(dederPkl, original.replace("Hello from typed config!", "Hello again!"))
        watch.awaitOutput("Cached: Hello again!")
        // the error of a config value task is shown, and the watch goes on
        os.write.over(dederPkl, original.replace("Hello from typed config!", ""))
        watch.awaitOutput("greeting must not be empty")
        os.write.over(dederPkl, original.replace("Hello from typed config!", "Hello fixed!"))
        watch.awaitOutput("Cached: Hello fixed!")
      }
    }
  }

  test("a watch goes on after a source files task fails, and after a file changes while deder.pkl is invalid") {
    withConsumer { consumerPath =>
      val dederPkl = consumerPath / "deder.pkl"
      val original = os.read(dederPkl)
      val helloFile = consumerPath / "hello.txt"
      os.write(helloFile, "one")
      withWatch(consumerPath, "helloFromFile") { watch =>
        watch.awaitOutput("From file: one")
        watch.awaitOutput("in watch mode")
        os.remove(helloFile)
        watch.awaitOutput("hello.txt does not exist")
        os.write(helloFile, "two")
        watch.awaitOutput("From file: two")

        os.write.over(dederPkl, original + "}")
        Thread.sleep(2000) // the server reads deder.pkl first, then sees the changed file
        os.write.over(helloFile, "three")
        watch.awaitOutput("Project state is not available")
        os.write.over(dederPkl, original)
        Thread.sleep(2000)
        os.write.over(helloFile, "four")
        watch.awaitOutput("From file: four")
      }
    }
  }

  test("a watched task runs again when a file of a source files task is deleted") {
    withConsumer { consumerPath =>
      val dir = consumerPath / "hello-dir"
      os.write(dir / "a.txt", "", createFolders = true)
      os.write(dir / "b.txt", "")
      withWatch(consumerPath, "helloFromDir") { watch =>
        watch.awaitOutput("From dir: [a.txt,b.txt]")
        watch.awaitOutput("in watch mode")
        os.remove(dir / "b.txt")
        watch.awaitOutput("From dir: [a.txt]")
        // a file added after the watch started
        os.write(dir / "c.txt", "")
        watch.awaitOutput("From dir: [a.txt,c.txt]")
        os.remove(dir / "a.txt")
        watch.awaitOutput("From dir: [c.txt]")
        os.remove(dir / "c.txt")
        watch.awaitOutput("From dir: []")
      }
    }
  }

  private class Watch(outFile: os.Path) {
    def awaitOutput(text: String): Unit = {
      val deadline = System.currentTimeMillis() + 60_000
      def out = if os.exists(outFile) then os.read(outFile) else ""
      while !out.contains(text) && System.currentTimeMillis() < deadline do Thread.sleep(200)
      assert(out.contains(text), s"'$text' not found in:\n$out")
    }
  }

  private def withWatch(consumerPath: os.Path, task: String)(test: Watch => Unit): Unit = {
    // in .deder/logs, which is not watched
    val outFile = consumerPath / ".deder/logs/watch.txt"
    os.makeDir.all(outFile / os.up)
    val process = os
      .proc("java", "-jar", dederClientPath, "exec", "-t", task, "--watch")
      .spawn(cwd = consumerPath, stdout = outFile, mergeErrIntoOut = true)
    try test(Watch(outFile))
    finally process.destroy()
  }

  private def withConsumer(test: os.Path => Unit): Unit = {
    val tempParent = RepoRoot.path / "tmp" / s"plugin-config-watch-${System.currentTimeMillis()}"
    val pluginPath = stageSiblingProject(tempParent, "hello-plugin")
    val consumerPath = stageSiblingProject(tempParent, "hello-plugin-consumer")
    // its own artifact: PluginIntegrationSuite can publish deder-hello-plugin at the same time
    for file <- Seq(pluginPath / "deder.pkl", pluginPath / "resources/HelloPluginModule.pkl") do {
      val text = os.read(file)
      assert(text.contains("deder-hello-plugin"), text)
      os.write.over(file, text.replace("deder-hello-plugin", "deder-hello-plugin-config-watch"))
    }
    try {
      val publishRes = executeDederCommand(pluginPath, "exec", "-m", "hello-plugin", "-t", "publishLocal")
      assertEquals(publishRes.exitCode, 0, publishRes.out.text() + publishRes.err.text())
      test(consumerPath)
    } finally {
      executeDederCommand(pluginPath, "shutdown")
      executeDederCommand(consumerPath, "shutdown")
    }
  }
}
