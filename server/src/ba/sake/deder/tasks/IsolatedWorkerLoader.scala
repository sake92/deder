package ba.sake.deder.tasks

import java.net.{URL, URLClassLoader}
import java.util.concurrent.ConcurrentHashMap
import scala.reflect.ClassTag
import scala.util.Using
import com.typesafe.scalalogging.StrictLogging
import ba.sake.deder.core.*
import ba.sake.deder.deps.{Dependency, DependencyResolverApi}

/** Loads a tool "worker" (e.g. a Scala.js or Scala Native linker bridge) together with the tool version a module needs,
  * so new tool releases work without a new Deder release. Also used to load rarely needed libraries on demand (e.g.
  * Bouncy Castle for PGP signing) instead of shipping them in the server JAR, see `loadBaseline`.
  *
  * Worker classes ship inside the server JAR, compiled against `baselineVersion` of the tool (declared as
  * `compileOnlyDeps`). They are defined by [[IsolatedWorkerLoader.WorkerClassLoader]] on top of the resolved tool JARs,
  * and talk to the server only through `sharedPrefixes` packages, which must use JDK types only. Workers are cached per
  * tool version for the lifetime of the server.
  *
  * @param toolName
  *   human readable tool name, for error messages
  * @param baselineVersion
  *   tool version the worker is compiled against. Unless `exactVersion`, older compatible versions use it too: newer
  *   linkers read older IR, and older tools may lack APIs the worker calls.
  * @param compatibleSegments
  *   how many leading version segments must match the baseline, e.g. 2 for `0.5.x`, 1 for `1.x`
  * @param implClassName
  *   worker implementation class. All classes in its package are defined from the server JAR.
  * @param toolDependencies
  *   tool version => Coursier dependency strings, with explicit Scala suffixes
  * @param exactVersion
  *   always use the requested tool version, also when it is older than `baselineVersion`. Needed when a newer tool
  *   does not work with an older runtime library, e.g. the Scala Native linker references runtime symbols that only
  *   the same version's `nativelib` has. The worker must then call APIs missing in older tools only when needed
  *   (the JVM resolves a method on its first call).
  */
class IsolatedWorkerLoader[W: ClassTag](
    toolName: String,
    val baselineVersion: String,
    compatibleSegments: Int,
    implClassName: String,
    sharedPrefixes: Seq[String],
    toolDependencies: String => Seq[String],
    exactVersion: Boolean = false
) extends StrictLogging {

  private val implPackage = implClassName.substring(0, implClassName.lastIndexOf('.') + 1)
  private val workers = new ConcurrentHashMap[String, W]()

  def load(
      requestedVersion: String,
      dependencyResolver: DependencyResolverApi,
      notifications: ServerNotificationsLogger
  ): W = loadVersion(toolVersionFor(requestedVersion), dependencyResolver, notifications)

  /** For tools pinned to `baselineVersion`, without a per-module version choice (e.g. Bouncy Castle for signing). */
  def loadBaseline(dependencyResolver: DependencyResolverApi, notifications: ServerNotificationsLogger): W =
    loadVersion(baselineVersion, dependencyResolver, notifications)

  private def loadVersion(
      toolVersion: String,
      dependencyResolver: DependencyResolverApi,
      notifications: ServerNotificationsLogger
  ): W = {
    val existing = workers.get(toolVersion)
    if existing != null then existing
    else {
      // Resolve outside of ConcurrentHashMap.computeIfAbsent: it would pin a virtual thread while fetching.
      val classpath = dependencyResolver.fetchFiles(dependencies(toolVersion), Some(notifications))
      val worker = createWorker(toolVersion, classpath)
      val raced = workers.putIfAbsent(toolVersion, worker)
      if raced != null then raced else worker
    }
  }

  def toolVersionFor(requestedVersion: String): String = {
    val requested = parseVersion(requestedVersion)
    val baseline = parseVersion(baselineVersion)
    if requested.take(compatibleSegments) != baseline.take(compatibleSegments) then
      throw DederException(
        s"$toolName $requestedVersion is not supported by this Deder version, " +
          s"only ${baseline.take(compatibleSegments).mkString(".")}.x versions are supported."
      )
    if !exactVersion && Ordering.Implicits.seqOrdering[Seq, Int].lt(requested, baseline) then baselineVersion
    else requestedVersion
  }

  private def parseVersion(version: String): Seq[Int] = {
    val numbers = version.takeWhile(c => c.isDigit || c == '.').split('.').filter(_.nonEmpty).map(_.toInt).toSeq
    if numbers.size < 3 then throw DederException(s"Invalid $toolName version: '$version'")
    numbers.take(3)
  }

  private def dependencies(toolVersion: String): Seq[Dependency] = {
    // The worker is compiled with Deder's Scala version, so its standard library must win over the
    // (older) one the tool depends on. Newer Scala standard libraries are backwards compatible.
    val serverScalaVersion = scala.util.Properties.versionNumberString
    (toolDependencies(toolVersion) :+ s"org.scala-lang:scala3-library_3:$serverScalaVersion")
      .map(Dependency.make(_, serverScalaVersion))
  }

  private def createWorker(toolVersion: String, classpath: Seq[os.Path]): W = {
    // Same as ClassLoaderUtils: other classloaders closing must not close JarFiles this long-lived loader uses.
    java.net.URLConnection.setDefaultUseCaches("jar", false)
    val urls = classpath.map(_.toNIO.toUri.toURL).toArray
    val loader = IsolatedWorkerLoader.WorkerClassLoader(
      urls,
      ClassLoaderUtils.createBridgeClassLoader(sharedPrefixes),
      implPackage
    )
    logger.debug(s"Loading $toolName $toolVersion worker with classpath: ${classpath.mkString(", ")}")
    loader.loadClass(implClassName).getDeclaredConstructor().newInstance() match {
      case w: W => w
      case other => throw DederException(s"$implClassName does not implement ${summon[ClassTag[W]].runtimeClass}")
    }
  }
}

object IsolatedWorkerLoader {

  /** Shared API comes from the bridge parent, everything else (Scala library, tool JARs) from the resolved classpath,
    * except the worker classes themselves: those are defined here from bytes in the server JAR, so they link against
    * this loader's tool classes.
    */
  private final class WorkerClassLoader(urls: Array[URL], parent: ClassLoader, implPackage: String)
      extends URLClassLoader(urls, parent) {

    private val serverLoader = classOf[WorkerClassLoader].getClassLoader

    override def loadClass(name: String, resolve: Boolean): Class[?] =
      if !name.startsWith(implPackage) then super.loadClass(name, resolve)
      else
        getClassLoadingLock(name).synchronized {
          val loaded = findLoadedClass(name)
          val c = if loaded != null then loaded else defineWorkerClass(name)
          if resolve then resolveClass(c)
          c
        }

    private def defineWorkerClass(name: String): Class[?] = {
      val resource = name.replace('.', '/') + ".class"
      val stream = serverLoader.getResourceAsStream(resource)
      if stream == null then throw new ClassNotFoundException(name)
      val bytes = Using.resource(stream)(_.readAllBytes())
      defineClass(name, bytes, 0, bytes.length)
    }
  }
}
