package ba.sake.deder.testing

import junit.framework.{TestCase, TestSuite}
import sbt.testing.{AnnotatedFingerprint, Fingerprint, Framework, Runner, SubclassFingerprint}
import ba.sake.deder.core.{ServerNotification, ServerNotificationsLogger}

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

  test("leaves out JUnit 3 classes that only a suite can create") {
    val runnable = Seq(
      classOf[DiscoveryJUnit3Tests],
      classOf[DiscoveryJUnit3Named],
      classOf[DiscoveryJUnit3Private],
      classOf[DiscoveryJUnit3Suite]
    )
    val discovered = discover(classOf[DiscoveryJUnit3Framework], runnable ++ Seq(classOf[DiscoveryJUnit3WithArguments]))
    assertEquals(discovered.toSet, runnable.map(_.getName).toSet)
  }

  test("JUnit 3 classes with @Test methods are JUnit 3 ones, otherwise junit-interface doesn't run them") {
    val classes = Seq(classOf[DiscoveryJUnit3Annotated], classOf[DiscoveryJUnit4Tests])
    val discovered = discoverTests(classOf[DiscoveryJUnitInterfaceFramework], classes)
    assertEquals(
      discovered.map(t => t.className -> t.fingerprint).toMap,
      Map(
        classOf[DiscoveryJUnit3Annotated].getName ->
          JsonableFingerprint.Subclass(classOf[TestCase].getName, isModule = false, requireNoArgConstructor = false),
        classOf[DiscoveryJUnit4Tests].getName -> JsonableFingerprint.Annotated("org.junit.Test", isModule = false)
      )
    )
  }

  test("a class that can't be loaded is reported once, and the others are still found") {
    val classesDir = os.temp.dir()
    val classLoader = java.net.URLClassLoader(Array(classesDir.toNIO.toUri.toURL), getClass.getClassLoader)
    try {
      os.write(classesDir / "Broken.class", "not a class file")
      val name = classOf[DiscoveryOuter].getName
      os.write(classesDir / os.SubPath(name.replace('.', '/') + ".class"), "", createFolders = true) // loaded from the parent
      val warnings = Seq.newBuilder[String]
      val notifications = ServerNotificationsLogger {
        case l: ServerNotification.Log if l.level == ServerNotification.LogLevel.WARNING => warnings += l.message
        case _                                                                           => ()
      }
      val discovered = DederTestDiscovery(
        classLoader = classLoader,
        testClassesDir = classesDir,
        testClasspath = Seq(classesDir),
        frameworkClassNames = Seq(classOf[DiscoveryOtherFramework].getName, classOf[DiscoveryJUnitFramework].getName),
        logger = DederTestLogger(notifications, "test")
      ).discover()
      assertEquals(discovered.map(_.testClasses.map(_.className)), Seq(Seq(name), Seq(name)))
      assertEquals(warnings.result().map(_.takeWhile(_ != ':')), Seq("Can't look for tests in class Broken"))
    } finally {
      classLoader.close()
      os.remove.all(classesDir)
    }
  }

  private def discover(
      framework: Class[? <: Framework],
      classes: Seq[Class[?]],
      emptyClasses: Seq[String] = Seq.empty
  ): Seq[String] = discoverTests(framework, classes, emptyClasses).map(_.className)

  private def discoverTests(
      framework: Class[? <: Framework],
      classes: Seq[Class[?]],
      emptyClasses: Seq[String] = Seq.empty
  ): Seq[DiscoveredFrameworkTest] = {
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
      ).discover().flatMap(_.testClasses)
    } finally os.remove.all(classesDir)
  }
}

class DiscoveryBase
class DiscoveryOuter extends DiscoveryBase
object DiscoveryOuter {
  class Nested extends DiscoveryBase
}

class DiscoveryJUnit3Tests extends TestCase {
  def testWorks(): Unit = ()
}
class DiscoveryJUnit3Named(name: String) extends TestCase(name)
// a mistake that JUnit reports
class DiscoveryJUnit3Private private () extends TestCase
class DiscoveryJUnit3WithArguments(name: String, size: Int) extends TestCase(name) {
  def testWorks(): Unit = assert(size > 0)
}
class DiscoveryJUnit3Suite(size: Int) extends TestCase
object DiscoveryJUnit3Suite {
  def suite(): junit.framework.Test = new TestSuite()
}

class DiscoveryJUnit3Annotated extends TestCase {
  @org.junit.Test def testWorks(): Unit = ()
}
class DiscoveryJUnit4Tests {
  @org.junit.Test def works(): Unit = ()
}

class DiscoveryJUnitFramework extends DiscoverySubclassFramework("JUnit", classOf[DiscoveryBase])
class DiscoveryOtherFramework extends DiscoverySubclassFramework("other", classOf[DiscoveryBase])
class DiscoveryJUnit3Framework extends DiscoverySubclassFramework("JUnit", classOf[TestCase])

abstract class DiscoverySubclassFramework(frameworkName: String, superclass: Class[?]) extends Framework {
  override def name(): String = frameworkName
  override def fingerprints(): Array[Fingerprint] = Array(new SubclassFingerprint {
    override def isModule(): Boolean = false
    override def superclassName(): String = superclass.getName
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

/** The same fingerprints as junit-interface, in the same order. */
class DiscoveryJUnitInterfaceFramework extends Framework {
  override def name(): String = "JUnit"
  override def fingerprints(): Array[Fingerprint] = Array(
    annotated("org.junit.runner.RunWith"),
    annotated("org.junit.Test"),
    new SubclassFingerprint {
      override def isModule(): Boolean = false
      override def superclassName(): String = classOf[TestCase].getName
      override def requireNoArgConstructor(): Boolean = false
    }
  )
  private def annotated(name: String): Fingerprint = new AnnotatedFingerprint {
    override def isModule(): Boolean = false
    override def annotationName(): String = name
  }
  override def runner(args: Array[String], remoteArgs: Array[String], testClassLoader: ClassLoader): Runner = ???
}
