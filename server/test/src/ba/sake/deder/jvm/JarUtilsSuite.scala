package ba.sake.deder.jvm

import ba.sake.deder.core.DederException
import java.util.jar.JarFile
import scala.util.Using
import munit.FunSuite

class JarUtilsSuite extends FunSuite {

  test("parseShadeRules loads the rules") {
    val file = os.temp("rule ba.sake.tupson.** ba.sake.deder.shaded.tupson.@1\n", suffix = ".rules")
    assertEquals(JarUtils.parseShadeRules(file).size, 1)
  }

  test("parseShadeRules fails on invalid rules, naming the file") {
    val file = os.temp("bogus app.** x.@1\n", suffix = ".rules")
    val error = intercept[DederException](JarUtils.parseShadeRules(file))
    assert(error.getMessage.contains(file.toString), error.getMessage)
  }

  test("mergeJars makes a multi-release JAR if any of the JARs is one, unless the manifest says otherwise") {
    val dir = os.temp.dir()
    os.write(dir / "classes" / "a.txt", "a", createFolders = true)
    def jar(name: String, manifest: JarManifest) = {
      JarUtils.createJar(dir / name, Seq(dir / "classes"), manifest)
      dir / name
    }
    val plain = jar("plain.jar", JarManifest.Default)
    val multiRelease = jar("multi-release.jar", JarManifest.Default.add(JarManifest.MultiRelease))
    def mergedIsMultiRelease(jars: Seq[os.Path], manifest: JarManifest = JarManifest.Default) = {
      JarUtils.mergeJars(dir / "merged.jar", jars, manifest, skip = _.endsWith("MANIFEST.MF"))
      Using.resource(new JarFile((dir / "merged.jar").toIO))(_.isMultiRelease)
    }
    assert(!mergedIsMultiRelease(Seq(plain)))
    assert(mergedIsMultiRelease(Seq(plain, multiRelease)))
    assert(!mergedIsMultiRelease(Seq(plain, multiRelease), JarManifest.Default.add("Multi-Release" -> "false")))
  }
}
