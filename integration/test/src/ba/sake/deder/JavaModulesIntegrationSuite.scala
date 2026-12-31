package ba.sake.deder

import java.lang.module.{ModuleDescriptor, ModuleFinder}
import scala.jdk.CollectionConverters.*

class JavaModulesIntegrationSuite extends BaseIntegrationSuite {

  test("modules are compiled, tested, run and packaged") {
    withTestProject("sample-projects/java-modules") { projectPath =>
      assert(exec(projectPath, "run", "app").contains("Hello lib"))
      val testOutput = exec(projectPath, "test", "app-test")
      assert(testOutput.contains("1 passed"), testOutput)

      exec(projectPath, "jar", "app")
      assertEquals(requires(descriptor(projectPath, "app")), Set("java.base", "lib", "org.slf4j"))
      exec(projectPath, "javadocJar", "lib")
    }
  }

  test("module-info.java of a module for Java 8 is compiled for Java 9") {
    withTestProject("sample-projects/java-modules") { projectPath =>
      exec(projectPath, "jar", "java8")
      assertEquals(requires(descriptor(projectPath, "java8")), Set("java.base", "org.slf4j"))
      val classes = projectPath / ".deder/out/java8/compile/classes"
      assertEquals(classFileVersion(classes / "java8/Java8.class"), 52)
      assertEquals(classFileVersion(classes / "module-info.class"), 53)

      os.remove(projectPath / "java8/src/module-info.java")
      exec(projectPath, "compile", "java8")
      assert(!os.exists(classes / "module-info.class"))
    }
  }

  test("changes of module-info.java recompile the module and those that depend on it") {
    withTestProject("sample-projects/java-modules") { projectPath =>
      exec(projectPath, "compile", "app")
      Seq(
        ("lib", "exports lib;", "package lib is not visible"),
        ("app", "requires org.slf4j;", "package org.slf4j is not visible")
      ).foreach { (module, directive, expectedError) =>
        val file = projectPath / module / "src/module-info.java"
        val content = os.read(file)
        os.write.over(file, content.replace(directive, ""))
        val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", "compile", "-m", "app")
        val output = res.out.text() + res.err.text()
        assert(res.exitCode != 0, output)
        assert(output.contains(expectedError), output)
        os.write.over(file, content)
        exec(projectPath, "compile", "app")
      }
    }
  }

  private def descriptor(projectPath: os.Path, module: String): ModuleDescriptor = {
    val jar = projectPath / ".deder/out" / module / "jar" / s"$module.jar"
    ModuleFinder.of(jar.toNIO).find(module).orElseThrow().descriptor()
  }

  private def requires(descriptor: ModuleDescriptor): Set[String] =
    descriptor.requires().asScala.map(_.name()).toSet

  private def classFileVersion(file: os.Path): Int = os.read.bytes(file)(7)

  private def exec(projectPath: os.Path, task: String, module: String): String = {
    val res = executeDederCommand(projectPath, "exec", "--no-color", "-t", task, "-m", module)
    val output = res.out.text() + res.err.text()
    assert(res.exitCode == 0, output)
    output
  }
}
