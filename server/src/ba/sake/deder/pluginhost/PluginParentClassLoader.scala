package ba.sake.deder.pluginhost

import java.net.{URL, URLClassLoader}
import scala.jdk.CollectionConverters.*
import dependency.Module
import ba.sake.deder.core.ClassLoaderUtils

/** Parent of every plugin classloader. It shares only the plugin API and the libraries in its signatures with the
  * server, and hides everything else on the server classpath (zinc, coursier, logback, ...). A plugin then always runs
  * with its own versions of its other dependencies, and cannot depend on server internals.
  */
object PluginParentClassLoader {

  /** Packages a plugin shares with the server: the API, the libraries its signatures use, and their own types that
    * leak into plugin code (e.g. `geny.Writable` in `os.write`, Pkl annotations on generated config classes).
    */
  val SharedPackages: Seq[String] = Seq(
    "ba.sake.deder.plugin.", // deder-plugin-api
    "ba.sake.deder.config.", // deder-config
    "scala.", // Scala 3 and Scala 2.13 standard libraries
    "ba.sake.tupson.",
    // tupson's derived codecs (`derives JsonRW` in plugin code) implement tupson interfaces with jsoniter types
    "com.github.plokhotnyuk.jsoniter_scala.core.",
    "os.",
    "geny.",
    "org.pkl."
  )

  /** The modules that provide [[SharedPackages]]. They are excluded when resolving a plugin's dependencies (and so are
    * their own dependencies, unless the plugin reaches them some other way), so a plugin gets these classes only from
    * the server. Everything else under the shared packages, such as `scala.xml` or `scala.util.parsing`, then comes
    * from the plugin's own JARs, at the versions it asked for (see [[PluginClassLoader]]).
    */
  val SharedModules: Seq[Module] = Seq(
    Module("ba.sake", "deder-plugin-api_3"),
    Module("ba.sake", "deder-config"),
    Module("org.scala-lang", "scala-library"),
    Module("org.scala-lang", "scala3-library_3"),
    Module("ba.sake", "tupson_3"),
    Module("com.github.plokhotnyuk.jsoniter-scala", "jsoniter-scala-core_3"),
    Module("com.lihaoyi", "os-lib_3"),
    Module("com.lihaoyi", "geny_3"),
    Module("org.pkl-lang", "pkl-config-java"),
    Module("org.pkl-lang", "pkl-core"),
    Module("org.pkl-lang", "pkl-parser")
  )

  def create(): ClassLoader = ClassLoaderUtils.createBridgeClassLoader(SharedPackages)
}

/** Loads classes and resources from the plugin's own JARs first, and only then from `parent`. Plugin JARs never
  * contain the shared modules (see [[PluginParentClassLoader.SharedModules]]), so the plugin API types always come
  * from the server, while a library the server also bundles (e.g. scala-parser-combinators) comes from the plugin.
  */
class PluginClassLoader(urls: Array[URL], parent: ClassLoader) extends URLClassLoader(urls, parent) {

  override protected def loadClass(name: String, resolve: Boolean): Class[?] =
    getClassLoadingLock(name).synchronized {
      val loaded = findLoadedClass(name) match {
        case null =>
          if name.startsWith("java.") then getParent.loadClass(name)
          else
            try findClass(name)
            catch case _: ClassNotFoundException => getParent.loadClass(name)
        case c => c
      }
      if resolve then resolveClass(loaded)
      loaded
    }

  override def getResource(name: String): URL =
    findResource(name) match {
      case null => getParent.getResource(name)
      case url  => url
    }

  override def getResources(name: String): java.util.Enumeration[URL] =
    (findResources(name).asScala ++ getParent.getResources(name).asScala).asJavaEnumeration
}
