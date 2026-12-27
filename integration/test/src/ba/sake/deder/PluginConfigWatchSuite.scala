package ba.sake.deder

class PluginConfigWatchSuite extends BaseIntegrationSuite {

  test("a watched task runs again when only the plugin config it depends on changes") {
    val tempParent = os.pwd / "tmp" / s"plugin-config-watch-${System.currentTimeMillis()}"
    val pluginPath = stageSiblingProject(tempParent, "hello-plugin")
    val consumerPath = stageSiblingProject(tempParent, "hello-plugin-consumer")
    // its own artifact: PluginIntegrationSuite can publish deder-hello-plugin at the same time
    for file <- Seq(pluginPath / "deder.pkl", pluginPath / "resources/HelloPluginModule.pkl") do {
      val text = os.read(file)
      assert(text.contains("deder-hello-plugin"), text)
      os.write.over(file, text.replace("deder-hello-plugin", "deder-hello-plugin-config-watch"))
    }
    val dederPkl = consumerPath / "deder.pkl"
    val original = os.read(dederPkl)
    val watchOut = consumerPath / "watch.txt"
    def awaitOutput(text: String): Unit = {
      val deadline = System.currentTimeMillis() + 60_000
      def out = if os.exists(watchOut) then os.read(watchOut) else ""
      while !out.contains(text) && System.currentTimeMillis() < deadline do Thread.sleep(200)
      assert(out.contains(text), s"'$text' not found in:\n$out")
    }

    try {
      val publishRes = executeDederCommand(pluginPath, "exec", "-m", "hello-plugin", "-t", "publishLocal")
      assertEquals(publishRes.exitCode, 0, publishRes.out.text() + publishRes.err.text())

      val watch = os
        .proc("java", "-jar", dederClientPath, "exec", "-t", "cachedHello", "--watch")
        .spawn(cwd = consumerPath, stdout = watchOut, mergeErrIntoOut = true)
      try {
        awaitOutput("Cached: Hello from typed config!")
        awaitOutput("in watch mode")
        os.write.over(dederPkl, original.replace("Hello from typed config!", "Hello again!"))
        awaitOutput("Cached: Hello again!")
      } finally watch.destroy()
    } finally {
      executeDederCommand(pluginPath, "shutdown")
      executeDederCommand(consumerPath, "shutdown")
    }
  }
}
