package ba.sake.deder.jvm

import java.util.jar.{Attributes, Manifest}

/**
 * Represents a JAR manifest.
 *
 * @param main   the main manifest attributes
 * @param groups additional attributes for named entries
 */
final class JarManifest private (
                                  val main: Map[String, String],
                                  val groups: Map[String, Map[String, String]]
                                ) {
  def add(entries: (String, String)*): JarManifest = copy(main = main ++ entries)

  def addGroup(group: String, entries: (String, String)*): JarManifest =
    copy(groups = groups + (group -> (groups.getOrElse(group, Map.empty) ++ entries)))

  private def copy(
                    main: Map[String, String] = main,
                    groups: Map[String, Map[String, String]] = groups
                  ): JarManifest = JarManifest(main, groups)

  override def toString: String = Seq(
    "main" -> main,
    "groups" -> groups
  ).map(p => s"${p._1}=${p._2}").mkString(getClass.getSimpleName + "(", ",", ")")

  /** Constructs a [[java.util.jar.Manifest]] from this JarManifest. */
  def build: Manifest = {
    val manifest = new Manifest
    val mainAttributes = manifest.getMainAttributes
    main.foreach { case (key, value) => mainAttributes.putValue(key, value) }
    val entries = manifest.getEntries
    for ((group, attribs) <- groups) {
      val attrib = new Attributes
      attribs.foreach { case (key, value) => attrib.putValue(key, value) }
      entries.put(group, attrib)
    }
    manifest
  }
}

object JarManifest {

  final val Empty: JarManifest = JarManifest()

  final val Default: JarManifest = JarManifest(
    main = Map[String, String](
      java.util.jar.Attributes.Name.MANIFEST_VERSION.toString -> "1.0",
      "Created-By" -> s"Deder build tool",
      "Tool" -> s"Deder build tool"
    )
  )

  /** Without it, the JVM ignores `META-INF/versions` of the JAR. */
  final val MultiRelease: (String, String) = java.util.jar.Attributes.Name.MULTI_RELEASE.toString -> "true"

  def apply(
             main: Map[String, String] = Map.empty,
             groups: Map[String, Map[String, String]] = Map.empty
           ): JarManifest = new JarManifest(main, groups)
  
}