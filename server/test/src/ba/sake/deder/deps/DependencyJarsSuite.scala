package ba.sake.deder.deps

class DependencyJarsSuite extends munit.FunSuite {

  private def withDirs(body: (os.Path, os.Path) => Unit): Unit = {
    val tmp = os.temp.dir()
    try body(tmp / "coursier", tmp / "m2")
    finally os.remove.all(tmp)
  }

  private def write(path: os.Path, content: String): os.Path = {
    os.write.over(path, content, createFolders = true)
    path
  }

  test("a release JAR in the coursier cache is hashed by its path inside the cache") {
    withDirs { (cache, _) =>
      val jar = write(cache / "https/repo/org/foo/bar/1.0/bar-1.0.jar", "v1")
      val before = DependencyJars.hashFile(jar, cache)
      write(jar, "v2")
      assertEquals(DependencyJars.hashFile(jar, cache), before)

      // the same JAR in another machine's coursier cache
      val otherCache = cache / os.up / "other-coursier"
      val otherJar = write(otherCache / "https/repo/org/foo/bar/1.0/bar-1.0.jar", "v1")
      assertEquals(DependencyJars.hashFile(otherJar, otherCache), before)
    }
  }

  test("a SNAPSHOT JAR in the coursier cache is hashed by its contents") {
    withDirs { (cache, _) =>
      val jar = write(cache / "https/repo/org/foo/bar/1.0-SNAPSHOT/bar-1.0-SNAPSHOT.jar", "v1")
      val before = DependencyJars.hashFile(jar, cache)
      write(jar, "v2")
      assertNotEquals(DependencyJars.hashFile(jar, cache), before)
    }
  }

  test("a JAR outside the coursier cache (local .m2) is hashed by its contents") {
    withDirs { (cache, m2) =>
      val jar = write(m2 / "org/foo/bar/1.0/bar-1.0.jar", "v1")
      val before = DependencyJars.hashFile(jar, cache)
      write(jar, "v2")
      assertNotEquals(DependencyJars.hashFile(jar, cache), before)
    }
  }
}
