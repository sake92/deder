package ba.sake.deder.scalanative

import java.net.{URL, URLClassLoader}
import java.util.concurrent.ConcurrentHashMap
import scala.util.Using
import com.typesafe.scalalogging.StrictLogging
import ba.sake.deder.{ClassLoaderUtils, DederException, ServerNotificationsLogger}
import ba.sake.deder.deps.{Dependency, DependencyResolverApi}
import ba.sake.deder.scalanative.workerapi.ScalaNativeWorker

/** Loads the Scala Native worker together with the `tools`/`test-runner` version a module needs, so new Scala Native
  * releases work without a new Deder release.
  *
  * Worker classes ship inside the server JAR, compiled against [[BaselineToolsVersion]] (declared as
  * `compileOnlyDeps`). They are defined by [[WorkerClassLoader]] on top of the resolved tools JARs, and talk to the
  * server only through `ba.sake.deder.scalanative.workerapi` and `sbt.testing`.
  */
object ScalaNativeWorkerLoader extends StrictLogging {

  /** Must match `versions.scalaNative` in Deder's own `deder.pkl` (the version the worker is compiled against). Older
    * 0.5.x modules are linked with this version: the linker reads older NIR, and older tools may lack APIs the worker
    * calls.
    */
  val BaselineToolsVersion = "0.5.12"

  private val WorkerImplPackage = "ba.sake.deder.scalanative.worker."
  private val WorkerImplClass = WorkerImplPackage + "ScalaNativeWorkerImpl"
  private val SharedPrefixes = Seq("ba.sake.deder.scalanative.workerapi.", "sbt.testing.")

  private val workers = new ConcurrentHashMap[String, ScalaNativeWorker]()

  def load(
      scalaNativeVersion: String,
      dependencyResolver: DependencyResolverApi,
      notifications: ServerNotificationsLogger
  ): ScalaNativeWorker = {
    val toolsVersion = toolsVersionFor(scalaNativeVersion)
    val existing = workers.get(toolsVersion)
    if existing != null then existing
    else {
      // Resolve outside of ConcurrentHashMap.computeIfAbsent: it would pin a virtual thread while fetching.
      val classpath = dependencyResolver.fetchFiles(workerDependencies(toolsVersion), Some(notifications))
      val worker = createWorker(classpath)
      val raced = workers.putIfAbsent(toolsVersion, worker)
      if raced != null then raced else worker
    }
  }

  private[scalanative] def toolsVersionFor(scalaNativeVersion: String): String = {
    val requested = parseVersion(scalaNativeVersion)
    val baseline = parseVersion(BaselineToolsVersion)
    if requested.take(2) != baseline.take(2) then
      throw DederException(
        s"Scala Native $scalaNativeVersion is not supported by this Deder version, " +
          s"only ${baseline.take(2).mkString(".")}.x versions are supported."
      )
    if Ordering.Implicits.seqOrdering[Seq, Int].lt(requested, baseline) then BaselineToolsVersion
    else scalaNativeVersion
  }

  private def parseVersion(version: String): Seq[Int] = {
    val numbers = version.takeWhile(c => c.isDigit || c == '.').split('.').filter(_.nonEmpty).map(_.toInt).toSeq
    if numbers.size < 3 then throw DederException(s"Invalid Scala Native version: '$version'")
    numbers.take(3)
  }

  private def workerDependencies(toolsVersion: String): Seq[Dependency] = {
    // The worker is compiled with Deder's Scala version, so its standard library must win over the
    // (older) one that tools depends on. Newer Scala 3 standard libraries are backwards compatible.
    val serverScalaVersion = scala.util.Properties.versionNumberString
    Seq(
      s"org.scala-native:tools_3:$toolsVersion",
      s"org.scala-native:test-runner_3:$toolsVersion",
      s"org.scala-lang:scala3-library_3:$serverScalaVersion"
    ).map(Dependency.make(_, serverScalaVersion))
  }

  private def createWorker(classpath: Seq[os.Path]): ScalaNativeWorker = {
    // Same as ClassLoaderUtils: other classloaders closing must not close JarFiles this long-lived loader uses.
    java.net.URLConnection.setDefaultUseCaches("jar", false)
    val urls = classpath.map(_.toNIO.toUri.toURL).toArray
    val loader = new WorkerClassLoader(urls, ClassLoaderUtils.createBridgeClassLoader(SharedPrefixes))
    logger.debug(s"Loading Scala Native worker with classpath: ${classpath.mkString(", ")}")
    loader
      .loadClass(WorkerImplClass)
      .getDeclaredConstructor()
      .newInstance()
      .asInstanceOf[ScalaNativeWorker]
  }

  /** Shared API comes from the bridge parent, everything else (Scala library, Scala Native tools) from the resolved
    * worker classpath, except the worker classes themselves: those are defined here from bytes in the server JAR, so
    * they link against this loader's tools. Lives as long as the server, cached per tools version.
    */
  private final class WorkerClassLoader(urls: Array[URL], parent: ClassLoader) extends URLClassLoader(urls, parent) {

    private val serverLoader = classOf[WorkerClassLoader].getClassLoader

    override def loadClass(name: String, resolve: Boolean): Class[?] =
      if !name.startsWith(WorkerImplPackage) then super.loadClass(name, resolve)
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
