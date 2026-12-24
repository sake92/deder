package ba.sake.deder

import java.util.zip.ZipFile
import scala.jdk.CollectionConverters.*
import scala.util.Using

class TestRunnerJarSuite extends BaseIntegrationSuite {

  // The runner shares a JVM with the project's tests, so an unshaded class can clash with the project's version.
  // Only the sbt test interfaces are shared on purpose.
  private val allowedPrefixes = Seq("shaded/", "sbt/testing/", "org/scalatools/testing/")

  test("test-runner JAR has only shaded classes") {
    val classes = Using.resource(new ZipFile(dederTestRunnerPath)) { jar =>
      jar.entries().asScala.map(_.getName).filter(_.endsWith(".class")).toSeq
    }
    assert(classes.exists(_.startsWith("shaded/")), s"No shaded classes in $dederTestRunnerPath")

    val unshaded = classes.filterNot(name => allowedPrefixes.exists(name.startsWith))
    val packages = unshaded.map(_.split('/').init.mkString(".")).distinct.sorted
    assert(packages.isEmpty, s"Add these packages to test-runner/shade.rules: ${packages.mkString(", ")}")
  }
}
