package ba.sake.deder.pluginhost

import ba.sake.deder.ClassLoaderUtils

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

  def create(): ClassLoader = ClassLoaderUtils.createBridgeClassLoader(SharedPackages)
}
