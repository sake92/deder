package ba.sake.deder

/** An ordered classpath. Concatenation via [[++]] removes duplicate entries keeping the LAST
  * occurrence, which preserves deder's existing classpath-shadowing order (the `reverse.distinct.reverse`
  * idiom that used to be copy-pasted across the compile/run classpath tasks).
  */
final case class Classpath(entries: Seq[os.Path]) {
  def ++(other: Classpath): Classpath =
    Classpath((entries ++ other.entries).reverse.distinct.reverse)

  /** Directories (the project's classes and resources) before JARs, each group in its current order, as Maven and sbt
    * do. Otherwise an external JAR of an older version of a module in this build (pulled in transitively, e.g. by a
    * library that depends on it) would shadow the module's own classes.
    */
  def directoriesFirst: Classpath = {
    val (jars, dirs) = entries.partition(p => p.ext == "jar" || p.ext == "zip")
    Classpath(dirs ++ jars)
  }
}

object Classpath {
  val empty: Classpath = Classpath(Seq.empty[os.Path])
}
