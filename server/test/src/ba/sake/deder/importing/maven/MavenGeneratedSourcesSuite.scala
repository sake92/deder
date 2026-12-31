package ba.sake.deder.importing.maven

import munit.FunSuite
import ba.sake.deder.core.{ServerNotification, ServerNotificationsLogger}

class MavenGeneratedSourcesSuite extends FunSuite {

  private val generatorPlugin =
    """<plugin>
      |  <groupId>org.codehaus.mojo</groupId><artifactId>templating-maven-plugin</artifactId>
      |  <executions><execution><goals><goal>filter-sources</goal></goals></execution></executions>
      |</plugin>""".stripMargin

  private def pom(root: os.Path, plugins: String): String =
    s"""<project>
       |  <groupId>com.example</groupId><artifactId>lib</artifactId><version>1.0.0</version>
       |  <build>
       |    <sourceDirectory>$root/src/main/java</sourceDirectory>
       |    <testSourceDirectory>$root/src/test/java</testSourceDirectory>
       |    <directory>$root/target</directory>
       |    <plugins>$plugins</plugins>
       |  </build>
       |</project>""".stripMargin

  /** Imports a build whose generators write `files` to `target`. Returns `deder.pkl`, warnings and Maven commands. */
  private def imported(plugins: String, files: Map[String, String], exitCode: Int = 0)(
      check: (os.Path, String, Seq[String], Seq[Seq[String]]) => Unit
  ): Unit = {
    val root = os.temp.dir()
    val warnings = Seq.newBuilder[String]
    val commands = Seq.newBuilder[Seq[String]]
    val logger = new ServerNotificationsLogger({
      case l: ServerNotification.Log if l.level == ServerNotification.LogLevel.WARNING => warnings += l.message
      case _                                                                          => ()
    })
    val importer = new MavenImporter(
      logger,
      (cmd, _) => {
        commands += cmd
        files.foreach((path, content) => os.write(root / "target" / os.SubPath(path), content, createFolders = true))
        exitCode
      }
    )
    val pkl = importer.importEffectivePom(pom(root, plugins), root)
    check(root, pkl, warnings.result(), commands.result())
  }

  test("generated sources are copied by their package, and added to the module") {
    imported(
      generatorPlugin,
      Map(
        "generated-sources/java-templates/com/example/Config.java" -> "package com.example;\nclass Config {}",
        // the package has nothing to do with the plugin's directories
        "generated-sources/com/example/Version.java" -> "// license\npackage com.example.version;\nclass Version {}",
        "generated-sources/annotations/com/example/Processed.java" -> "package com.example;\nclass Processed {}",
        "generated-sources/java-templates/notes.txt" -> "not a source",
        "generated-test-sources/protobuf/java/com/example/Proto.java" -> "package com.example;\nclass Proto {}"
      )
    ) { (root, pkl, warnings, commands) =>
      val copied = os.walk(root / "src_generated").filter(os.isFile(_)).map(_.subRelativeTo(root / "src_generated").toString)
      assertEquals(
        copied.toSet,
        Set("main/com/example/Config.java", "main/com/example/version/Version.java", "test/com/example/Proto.java")
      )
      assert(pkl.contains("    sources {\n      \"src_generated/main\"\n    }"), pkl)
      assert(pkl.contains("    sources = new Listing {\n      \"src_generated/test\"\n    }"), pkl)
      assert(clue(warnings).exists(_.startsWith("Copied 3 files")))
      assert(commands.head.contains("-Dmaven.main.skip=true"), commands)
    }
  }

  test("sources that were generated before Maven failed are copied, with a warning") {
    imported(generatorPlugin, Map("generated-sources/x/A.java" -> "package a;\nclass A {}"), exitCode = 1) {
      (root, _, warnings, _) =>
        assert(os.exists(root / "src_generated/main/a/A.java"))
        assert(clue(warnings).exists(_.contains("some generated sources can be missing")))
    }
  }

  test("Maven doesn't run if no plugin can generate sources") {
    imported(generatorPlugin.replace("templating-maven-plugin", "maven-jar-plugin"), Map.empty) { (_, pkl, warnings, commands) =>
      assertEquals(commands, Seq.empty)
      assertEquals(warnings, Seq.empty)
      assert(!pkl.contains("src_generated"), pkl)
    }
  }
}
