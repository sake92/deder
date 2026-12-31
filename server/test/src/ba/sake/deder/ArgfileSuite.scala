package ba.sake.deder

import ba.sake.deder.core.*

class ArgfileSuite extends munit.FunSuite {

  private def p(s: String) = os.Path(s)

  test("write creates file with expected content when jvmOptions are non-empty") {
    val dir = os.temp.dir()
    val cp = Classpath(Seq(p("/a.jar"), p("/b.jar")))
    val file = Argfile.write(dir, "run", Seq("-Dfoo=bar", "-Xmx2g"), cp)

    assert(file.ext == "txt")
    assert(file.last.contains("run-jvm-opts"), s"filename should contain 'run-jvm-opts'")

    val content = os.read(file)
    val expectedClasspath = Seq(p("/a.jar"), p("/b.jar")).mkString(java.io.File.pathSeparator)
    val expected = s"-Dfoo=bar\n-Xmx2g\n-cp\n$expectedClasspath"
    assertEquals(content, expected)
  }

  test("write creates file with expected content when jvmOptions are empty") {
    val dir = os.temp.dir()
    val cp = Classpath(Seq(p("/x.jar"), p("/y.jar")))
    val file = Argfile.write(dir, "scalafix", Seq.empty, cp)

    val content = os.read(file)
    val expectedClasspath = Seq(p("/x.jar"), p("/y.jar")).mkString(java.io.File.pathSeparator)
    val expected = s"-cp\n$expectedClasspath"
    assertEquals(content, expected)
  }

  test("javaCommand uses an argument file, and on Java 8 a JAR with the classpath in its manifest") {
    val dir = os.temp.dir()
    val classes = dir / "my classes"
    os.makeDir(classes)
    val jar = dir / "lib.jar"
    os.write(jar, "")
    def command(javaHome: os.Path) =
      Argfile.javaCommand(Some(javaHome), dir / "out", "run", Seq("-Xmx1g"), Classpath(Seq(classes, jar)), "a.Main", Seq("x"))

    val jdk21 = dir / "jdk21"
    assertEquals(command(jdk21), Seq(JvmUtils.javaBinary(Some(jdk21)), s"@${dir / "out/run-jvm-opts.txt"}"))

    val jdk8 = dir / "jdk8"
    os.write(jdk8 / "jre/lib/rt.jar", "", createFolders = true)
    val classpathJar = dir / "out/run-classpath.jar"
    assertEquals(
      command(jdk8),
      Seq(JvmUtils.javaBinary(Some(jdk8)), "-Xmx1g", "-cp", classpathJar.toString, "a.Main", "x")
    )
    val jarFile = new java.util.jar.JarFile(classpathJar.toIO)
    try
      assertEquals(
        jarFile.getManifest.getMainAttributes.getValue("Class-Path"),
        s"${classes.toNIO.toUri} ${jar.toNIO.toUri}"
      )
    finally jarFile.close()
  }

  test("write rejects invalid keys") {
    val dir = os.temp.dir()
    val cp = Classpath(Seq(p("/cp.jar")))
    intercept[IllegalArgumentException] {
      Argfile.write(dir, "my key", Seq.empty, cp)
    }
    intercept[IllegalArgumentException] {
      Argfile.write(dir, "", Seq.empty, cp)
    }
  }

  test("write creates parent directories if needed") {
    val parent = os.temp.dir()
    val dir = parent / "nested" / "dir"
    val cp = Classpath(Seq(p("/cp.jar")))
    val file = Argfile.write(dir, "run", Seq.empty, cp)

    assert(os.exists(file))
  }
}
