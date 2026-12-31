package ba.sake.deder

import java.lang.module.ModuleFinder
import java.util.jar.JarFile
import scala.jdk.CollectionConverters.*
import scala.util.Using

class MultiReleaseIntegrationSuite extends BaseIntegrationSuite {

  // the fixture is for Java 11, 17 and 21, all of which JDK 21+ can compile for and pretend to be
  private val expectedByJavaVersion = Seq(11 -> "base/base helper", 17 -> "base/17 helper", 21 -> "21/17 helper")

  test("run, tests and assembly use the classes for the Java version they run on") {
    withTestProject("sample-projects/multi-release") { projectPath =>
      val runOutput = exec(projectPath, "run", "app")
      assert(runOutput.contains("app uses 21/17 helper"), runOutput)

      Seq("test", "testInMemory").foreach { task =>
        val output = exec(projectPath, task, "lib-test")
        assert(output.contains("1 passed"), s"$task: $output")
      }
      // the same test expects the base classes there
      val oldJavaOutput = exec(projectPath, "test", "lib-old-java-test")
      assert(oldJavaOutput.contains("1 passed"), oldJavaOutput)

      exec(projectPath, "assembly", "app")
      val assemblyJar = projectPath / ".deder/out/app/assembly/out.jar"
      expectedByJavaVersion.foreach { (version, expected) =>
        val output = os.proc("java", s"-Djdk.util.jar.version=$version", "-jar", assemblyJar).call().out.text()
        assert(output.contains(s"app uses $expected"), s"Java $version: $output")
      }
    }
  }

  test("the JAR and the sources JAR have the files of all versions") {
    withTestProject("sample-projects/multi-release") { projectPath =>
      exec(projectPath, "jar", "lib")
      val (classes, isMultiRelease) =
        Using.resource(new JarFile((projectPath / ".deder/out/lib/jar/lib.jar").toIO)) { jar =>
          (entries(jar), jar.isMultiRelease)
        }
      assert(isMultiRelease)
      assertEquals(
        classes,
        Set(
          "META-INF/MANIFEST.MF",
          "lib/Platform.class",
          "lib/Helper.class",
          "META-INF/versions/17/module-info.class",
          "META-INF/versions/17/lib/Helper.class",
          "META-INF/versions/17/lib/Helper$Name.class",
          "META-INF/versions/21/lib/Platform.class"
        )
      )

      exec(projectPath, "sourcesJar", "lib")
      val sources =
        Using.resource(new JarFile((projectPath / ".deder/out/lib/sourcesJar/lib-sources.jar").toIO))(entries)
      assertEquals(
        sources,
        Set(
          "lib/Platform.java",
          "lib/Helper.java",
          "META-INF/versions/17/module-info.java",
          "META-INF/versions/17/lib/Helper.java",
          "META-INF/versions/21/lib/Platform.java"
        )
      )
    }
  }

  test("module-info.java of a version exports packages of the module's other sources") {
    withTestProject("sample-projects/multi-release") { projectPath =>
      // only `src` has the package `api`
      os.write(projectPath / "lib/src/api/Api.java", "package api; public class Api {}", createFolders = true)
      os.write.over(
        projectPath / "lib/src-java17/module-info.java",
        "module lib { requires org.slf4j; exports lib; exports api; }"
      )
      val configFile = projectPath / "deder.pkl"
      val config = os.read(configFile)
      val option = "multiReleaseSources {"
      assert(config.contains(option))
      os.write.over(configFile, config.replace(option, s"""deps { "org.slf4j:slf4j-api:2.0.16" }; $option"""))
      exec(projectPath, "jar", "lib")
      val jar = projectPath / ".deder/out/lib/jar/lib.jar"
      val module = ModuleFinder.of(jar.toNIO).find("lib").orElseThrow().descriptor()
      assertEquals(module.exports().asScala.map(_.source()).toSet, Set("lib", "api"))
      assertEquals(module.requires().asScala.map(_.name()).toSet, Set("java.base", "org.slf4j"))
      assert(exec(projectPath, "run", "app").contains("app uses 21/17 helper"))
    }
  }

  test("changes of the versioned sources and of their config are picked up") {
    withTestProject("sample-projects/multi-release") { projectPath =>
      assert(exec(projectPath, "run", "app").contains("app uses 21/17 helper"))

      val platform21 = projectPath / "lib/src-java21/lib/Platform.java"
      val source = os.read(platform21)
      os.write.over(platform21, source.replace("Helper.only17()", "Helper.missing()"))
      val failed = executeDederCommand(projectPath, "exec", "--no-color", "-t", "compile", "-m", "lib")
      val failedOutput = failed.out.text() + failed.err.text()
      assert(failed.exitCode != 0, failedOutput)
      assert(failedOutput.replace('\\', '/').contains("lib/src-java21/lib/Platform.java:12:"), failedOutput)
      assert(failedOutput.contains("1 error"), failedOutput)

      os.write.over(platform21, source.replace("\"21\"", "\"changed\""))
      val changedOutput = exec(projectPath, "run", "app")
      assert(changedOutput.contains("app uses changed/17 helper"), changedOutput)

      val configFile = projectPath / "deder.pkl"
      val config = os.read(configFile)
      val java21 = """["21"] {}"""
      assert(config.contains(java21))
      os.write.over(configFile, config.replace(java21, ""))
      val removedOutput = exec(projectPath, "run", "app")
      assert(removedOutput.contains("app uses base/17 helper"), removedOutput)

      Seq(
        """["21"] { sources { "src-java12" } }""" -> "directory not found",
        java21.replace("\"21\"", "\"11\"") -> "must be newer than its `javaVersion` (11)"
      ).foreach { (replacement, expectedError) =>
        os.write.over(configFile, config.replace(java21, replacement))
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "compile", "-m", "lib")
        val output = res.out.text() + res.err.text()
        assert(res.exitCode != 0, output)
        assert(output.contains(expectedError), output)
      }
    }
  }

  test("the Maven layout has the versioned sources next to src/main/java") {
    withTestProject("sample-projects/multi-release") { projectPath =>
      val lib = projectPath / "lib"
      os.makeDir.all(lib / "src/main")
      os.move(lib / "src/lib", lib / "src/main/java/lib", createFolders = true)
      os.move(lib / "src-java21", lib / "src/main/java21")
      val configFile = projectPath / "deder.pkl"
      os.write.over(configFile, os.read(configFile).replace("""root = "lib"""", "root = \"lib\"\n  layout = \"maven\""))
      val output = exec(projectPath, "run", "app")
      assert(output.contains("app uses 21/17 helper"), output)
    }
  }

  private def exec(projectPath: os.Path, task: String, module: String): String = {
    val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", task, "-m", module)
    val output = res.out.text() + res.err.text()
    assert(res.exitCode == 0, output)
    output
  }

  private def entries(jar: JarFile): Set[String] =
    jar.entries().asScala.filterNot(_.isDirectory).map(_.getName).toSet
}
