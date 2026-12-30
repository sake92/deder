package ba.sake.deder.testing

import sbt.testing.{AnnotatedFingerprint, Fingerprint, Framework, Runner}
import ba.sake.deder.core.ServerNotificationsLogger

class DederTestDiscoverySuite extends munit.FunSuite {

  // in Scala.js and Scala Native, `org.junit.Test` is a Scala annotation, so reflection doesn't see it
  for suffix <- Seq("$scalajs$junit$bootstrapper$", "$scalajs$junit$bootstrapper", "$scalanative$junit$bootstrapper$")
  do
    test(s"finds JUnit classes by their $suffix") {
      val classesDir = os.temp.dir()
      try {
        for cls <- Seq(classOf[DiscoveryWithTests], classOf[DiscoveryHelper]) do {
          val file = os.SubPath(cls.getName.replace('.', '/') + ".class")
          os.write(classesDir / file, os.read.bytes(os.resource(getClass.getClassLoader) / file), createFolders = true)
        }
        val packageDir = classesDir / os.SubPath(classOf[DiscoveryWithTests].getPackageName.replace('.', '/'))
        os.write(packageDir / s"DiscoveryWithTests$suffix.class", "")

        val discovered = DederTestDiscovery(
          classLoader = getClass.getClassLoader,
          testClassesDir = classesDir,
          testClasspath = Seq(classesDir),
          frameworkClassNames = Seq(classOf[DiscoveryScalaAnnotationFramework].getName),
          logger = DederTestLogger(ServerNotificationsLogger(_ => ()), "test")
        ).discover()

        assertEquals(discovered.flatMap(_.testClasses.map(_.className)), Seq(classOf[DiscoveryWithTests].getName))
      } finally os.remove.all(classesDir)
    }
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
