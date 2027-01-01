package ba.sake.deder.testing

import java.lang.annotation.Annotation
import java.lang.reflect.Modifier
import sbt.testing.*

class DederTestDiscovery(
    classLoader: ClassLoader,
    testClassesDir: os.Path,
    testClasspath: Seq[os.Path],
    frameworkClassNames: Seq[String],
    logger: DederTestLogger
) {

  // each class is checked for every framework and fingerprint, but reported once
  private val unloadableClasses = scala.collection.mutable.Set.empty[String]

  def discover(): Seq[DiscoveredFrameworkTests] =
    discoverTests(discoverFrameworks()).map { case (framework, tests) =>
      DiscoveredFrameworkTests(
        framework.name(),
        framework.getClass.getName,
        tests.map(t => DiscoveredFrameworkTest(t._1, JsonableFingerprint.fromSbt(t._2)))
      )
    }

  private def discoverTests(frameworks: Seq[Framework]): Seq[(Framework, Seq[(String, Fingerprint)])] =
    frameworks.map { framework =>
      val testClasses = discoverTestsForFramework(framework)
      (framework, testClasses)
    }

  private def discoverFrameworks(): Seq[Framework] =
    val frameworks = frameworkClassNames.distinct.flatMap { className =>
      try {
        val cls = classLoader.loadClass(className)
        Some(cls.getDeclaredConstructor().newInstance().asInstanceOf[Framework])
      } catch {
        case _: ClassNotFoundException => None
        case e: Exception =>
          logger.warn(s"Failed to load framework $className: ${e.getMessage}")
          None
      }
    }
    if (frameworks.isEmpty) {
      logger.warn(
        "No test frameworks found on the classpath. Tried to load the following frameworks: " +
          frameworkClassNames.mkString(", ")
      )
    } else {
      logger.debug(s"Discovered test frameworks: ${frameworks.map(_.name()).mkString(", ")}")
    }
    frameworks
  end discoverFrameworks

  private def discoverTestsForFramework(framework: Framework): Seq[(String, Fingerprint)] = {
    if framework.name() == "Jupiter" then {
      discoverJupiterTests.map(_ -> framework.fingerprints.head)
    } else {
      val fingerprints =
        if framework.name() == "JUnit" then testAnnotationLast(framework.fingerprints()) else framework.fingerprints().toSeq
      val allClasses = findClassFiles()
      val testClasses = if framework.name() == "JUnit" then allClasses.filterNot(c => isNested(c) || isCreatedByJUnit3Suite(c)) else allClasses
      testClasses.flatMap { className =>
        fingerprints.collectFirst {
          case fp if matchesFingerprint(className, fp, classLoader) =>
            // sbt test interface spec: for module classes, the framework expects the name
            // WITHOUT the trailing "$". The framework appends "$" based on isModule().
            val fpIsModule = fp match {
              case sub: SubclassFingerprint => sub.isModule
              case ann: AnnotatedFingerprint => ann.isModule
              case _ => false
            }
            val normalizedName = if fpIsModule then className.stripSuffix("$") else className
            (normalizedName, fp)
        }
      }
    }
  }

  /** junit-interface doesn't run a JUnit 3 `TestCase` that is passed as a class with `@Test` methods, although it can have
    * them too. sbt passes such a class once for each matching fingerprint, Deder only for the first one.
    */
  private def testAnnotationLast(fingerprints: Array[Fingerprint]): Seq[Fingerprint] = {
    val (testAnnotation, others) = fingerprints.toSeq.partition {
      case f: AnnotatedFingerprint => f.annotationName() == "org.junit.Test"
      case _                       => false
    }
    others ++ testAnnotation
  }

  /** sbt and Maven don't run nested JUnit 4 classes on their own. Those that should run are run by their outer class, e.g.
    * with `@RunWith(Enclosed.class)`, so they would run twice.
    */
  private def isNested(className: String): Boolean =
    try classLoader.loadClass(className).getEnclosingClass != null
    catch {
      // matchesFingerprint reports classes that can't be loaded
      case _: Exception | _: LinkageError => false
    }

  /** Subclasses of JUnit 3's `TestCase` whose constructors all need arguments, other than the name of the test. JUnit can't
    * create them and reports them as failed, but a suite in another class can, with its own arguments.
    */
  private def isCreatedByJUnit3Suite(className: String): Boolean =
    try {
      val cls = classLoader.loadClass(className)
      val isTestCase = Iterator.iterate[Class[?]](cls)(_.getSuperclass).takeWhile(_ != null).exists(_.getName == "junit.framework.TestCase")
      def canBeCreated = cls.getDeclaredConstructors.map(_.getParameterTypes.toSeq).exists(p => p.isEmpty || p == Seq(classOf[String]))
      def hasSuite = cls.getMethods.exists(m => m.getName == "suite" && m.getParameterCount == 0)
      def hasRunner = cls.getAnnotations.exists(_.annotationType.getName == "org.junit.runner.RunWith")
      isTestCase && !canBeCreated && !hasSuite && !hasRunner
    } catch {
      case _: Exception | _: LinkageError => false
    }

  private def findClassFiles(): Seq[String] = {
    if os.exists(testClassesDir) then
      os.walk(testClassesDir)
        .filter(_.last.endsWith(".class"))
        .map(_.subRelativeTo(testClassesDir))
        .map(_.segments.mkString(".").stripSuffix(".class"))
    else Seq.empty
  }

  private def matchesFingerprint(
      className: String,
      fingerprint: Fingerprint,
      classLoader: ClassLoader
  ): Boolean = {
    try {
      val cls = classLoader.loadClass(className)
      if (cls.isInterface || Modifier.isAbstract(cls.getModifiers)) {
        return false
      }
      fingerprint match {
        case sub: SubclassFingerprint =>
          val superCls = classLoader.loadClass(sub.superclassName())
          superCls.isAssignableFrom(cls) && sub.isModule == isModule(cls)
        case f: AnnotatedFingerprint =>
          val loadedCls = classLoader.loadClass(f.annotationName())
          if !loadedCls.isAnnotation then return f.isModule == isModule(cls) && hasJUnitBootstrapper(className)
          val annotationCls = loadedCls.asInstanceOf[Class[Annotation]]
          f.isModule == isModule(cls) && (
            cls.isAnnotationPresent(annotationCls) ||
              cls.getDeclaredMethods.exists(_.isAnnotationPresent(annotationCls)) ||
              cls.getMethods.exists(m => m.isAnnotationPresent(annotationCls) && Modifier.isPublic(m.getModifiers))
          )
      }
    } catch {
      case e: Exception =>
        logger.debug(s"Failed to match fingerprint for class $className: ${e.getMessage}")
        false
      // e.g. a class in the signature of one of its methods is missing
      case e: LinkageError =>
        if unloadableClasses.add(className) then logger.warn(s"Can't look for tests in class $className: $e")
        false
    }
  }

  /** `org.junit.Test` of Scala.js and Scala Native is a Scala annotation, which reflection can't see. Their JUnit
    * compiler plugins generate a bootstrapper for each test class, and the framework runs only classes that have one.
    */
  private def hasJUnitBootstrapper(className: String): Boolean = {
    val classFile = testClassesDir / os.SubPath(className.replace('.', '/'))
    DederTestDiscovery.JUnitBootstrapperSuffixes.exists { suffix =>
      os.exists(classFile / os.up / s"${classFile.last}$suffix.class")
    }
  }

  private def isModule(cls: Class[?]): Boolean = {
    cls.getName.endsWith("$")
  }

  private def discoverJupiterTests = {
    DiscoverJunit5Tests.discover(classLoader, testClassesDir, testClasspath)
  }
}

object DederTestDiscovery {

  // Scala 3's own Scala.js JUnit support leaves out the last `$`
  private val JUnitBootstrapperSuffixes = for
    platform <- Seq("scalajs", "scalanative")
    end <- Seq("$", "")
  yield s"$$$platform$$junit$$bootstrapper$end"
}
