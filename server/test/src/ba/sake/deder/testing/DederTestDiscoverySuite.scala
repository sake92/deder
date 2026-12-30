package ba.sake.deder.testing

import sbt.testing.{AnnotatedFingerprint, Fingerprint, Framework, Runner, SubclassFingerprint}
import ba.sake.deder.core.ServerNotificationsLogger

class DederTestDiscoverySuite extends munit.FunSuite {

  // in Scala.js and Scala Native, `org.junit.Test` is a Scala annotation, so reflection doesn't see it
  for suffix <- Seq("$scalajs$junit$bootstrapper$", "$scalajs$junit$bootstrapper", "$scalanative$junit$bootstrapper$")
  do
    test(s"finds JUnit classes by their $suffix") {
      val discovered = discover(
        classOf[DiscoveryScalaAnnotationFramework],
        Seq(classOf[DiscoveryWithTests], classOf[DiscoveryHelper]),
        emptyClasses = Seq(classOf[DiscoveryWithTests].getName + suffix)
      )
      assertEquals(discovered, Seq(classOf[DiscoveryWithTests].getName))
    }

  test("leaves out nested classes only for JUnit 4") {
    val classes = Seq(classOf[DiscoveryOuter], classOf[DiscoveryOuter.Nested])
    assertEquals(discover(classOf[DiscoveryJUnitFramework], classes), Seq(classOf[DiscoveryOuter].getName))
    assertEquals(discover(classOf[DiscoveryOtherFramework], classes).toSet, classes.map(_.getName).toSet)
  }

  private def discover(
      framework: Class[? <: Framework],
      classes: Seq[Class[?]],
      emptyClasses: Seq[String] = Seq.empty
  ): Seq[String] = {
    def file(className: String) = os.SubPath(className.replace('.', '/') + ".class")
    val classesDir = os.temp.dir()
    try {
      for cls <- classes do
        os.write(
          classesDir / file(cls.getName),
          os.read.bytes(os.resource(getClass.getClassLoader) / file(cls.getName)),
          createFolders = true
        )
      for name <- emptyClasses do os.write(classesDir / file(name), "", createFolders = true)
      DederTestDiscovery(
        classLoader = getClass.getClassLoader,
        testClassesDir = classesDir,
        testClasspath = Seq(classesDir),
        frameworkClassNames = Seq(framework.getName),
        logger = DederTestLogger(ServerNotificationsLogger(_ => ()), "test")
      ).discover().flatMap(_.testClasses.map(_.className))
    } finally os.remove.all(classesDir)
  }
}

class DiscoveryBase
class DiscoveryOuter extends DiscoveryBase
object DiscoveryOuter {
  class Nested extends DiscoveryBase
}

class DiscoveryJUnitFramework extends DiscoverySubclassFramework("JUnit")
class DiscoveryOtherFramework extends DiscoverySubclassFramework("other")

abstract class DiscoverySubclassFramework(frameworkName: String) extends Framework {
  override def name(): String = frameworkName
  override def fingerprints(): Array[Fingerprint] = Array(new SubclassFingerprint {
    override def isModule(): Boolean = false
    override def superclassName(): String = classOf[DiscoveryBase].getName
    override def requireNoArgConstructor(): Boolean = true
  })
  override def runner(args: Array[String], remoteArgs: Array[String], testClassLoader: ClassLoader): Runner = ???
}

class DiscoveryScalaAnnotation extends scala.annotation.StaticAnnotation

class DiscoveryWithTests {
  @DiscoveryScalaAnnotation def works(): Unit = ()
}

class DiscoveryHelper

class DiscoveryScalaAnnotationFramework extends Framework {
  override def name(): String = "JUnit"
  override def fingerprints(): Array[Fingerprint] = Array(new AnnotatedFingerprint {
    override def isModule(): Boolean = false
    override def annotationName(): String = classOf[DiscoveryScalaAnnotation].getName
  })
  override def runner(args: Array[String], remoteArgs: Array[String], testClassLoader: ClassLoader): Runner = ???
}
