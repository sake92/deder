package ba.sake.deder.core

/** An ordered classpath. Concatenation via [[++]] removes duplicate entries keeping the LAST
  * occurrence, which preserves deder's existing classpath-shadowing order (the `reverse.distinct.reverse`
  * idiom that used to be copy-pasted across the compile/run classpath tasks).
  */
final case class Classpath(entries: Seq[os.Path]) {
  def ++(other: Classpath): Classpath =
    Classpath((entries ++ other.entries).reverse.distinct.reverse)

  /** The project's classes and resources, without external JARs. */
  def directories: Classpath = Classpath(entries.filterNot(p => p.ext == "jar" || p.ext == "zip"))
}

object Classpath {
  val empty: Classpath = Classpath(Seq.empty[os.Path])
}
