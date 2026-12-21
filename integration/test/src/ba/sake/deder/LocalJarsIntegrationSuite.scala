package ba.sake.deder

import java.util.jar.{JarEntry, JarOutputStream}
import javax.tools.ToolProvider
import scala.util.Using

class LocalJarsIntegrationSuite extends BaseIntegrationSuite {

  test("local JARs are on the classpath of the module and its dependents, and changes to them are picked up") {
    withTestProject("sample-projects/local-jars") { projectPath =>
      buildVendorJar(projectPath, "hello v1")
      locally {
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "run", "-m", "app")
        val out = res.out.text()
        assert(res.exitCode == 0, s"exit=${res.exitCode}, stderr=${res.err.text()}\nstdout=$out")
        assert(out.contains("common: hello v1, app: hello v1"), out)
      }

      // same path, new contents: the JAR's content hash changes
      buildVendorJar(projectPath, "hello v2")
      locally {
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "assembly", "-m", "app")
        assert(res.exitCode == 0, s"exit=${res.exitCode}, stderr=${res.err.text()}")
        val assemblyOut = os.proc("java", "-jar", projectPath / ".deder/out/app/assembly/out.jar")
          .call(check = false)
        assert(assemblyOut.out.text().contains("common: hello v2, app: hello v2"), assemblyOut.out.text())
      }

      os.write.over(projectPath / "deder.pkl", os.read(projectPath / "deder.pkl").replace("lib/vendor.jar", "lib/missing.jar"))
      locally {
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "compile", "-m", "app")
        val allOut = res.out.text() + res.err.text()
        assert(res.exitCode != 0, allOut)
        assert(allOut.contains("Local JAR of module `common` not found"), allOut)
      }
    }
  }

  private def buildVendorJar(projectPath: os.Path, greeting: String): Unit = {
    val srcDir = projectPath / "tmp-jarsrc"
    os.remove.all(srcDir)
    val source = srcDir / "vendor/Greeter.java"
    os.write(source, os.read(projectPath / "jarsrc/vendor/Greeter.java").replace("__GREETING__", greeting), createFolders = true)
    val exitCode = ToolProvider.getSystemJavaCompiler.run(null, null, null, "-proc:none", "--release", "17", source.toString)
    assert(exitCode == 0, "javac failed")
    val jarPath = projectPath / "common/lib/vendor.jar"
    os.makeDir.all(jarPath / os.up)
    Using.resource(JarOutputStream(os.write.over.outputStream(jarPath))) { jar =>
      jar.putNextEntry(JarEntry("vendor/Greeter.class"))
      jar.write(os.read.bytes(srcDir / "vendor/Greeter.class"))
      jar.closeEntry()
    }
  }
}
