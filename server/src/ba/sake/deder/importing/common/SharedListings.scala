package ba.sake.deder.importing.common

/** Finds what the listings of an imported build have in common, so it can be written once. */
object SharedListings {

  /** Items for `name = new Listing { ... }`. The schema takes the default directory, if it's the first one, for "not set",
    * so a directory with that name must come after it.
    */
  def replacing(name: String, items: Seq[String]): Seq[String] =
    items.headOption.filter(i => Map("sources" -> "\"src\"", "resources" -> "\"resources\"").get(name).contains(i)).toSeq ++ items

  /** For fewer lines than this, sharing isn't worth it. */
  val MinSavedLines = 6

  /** The items that listings start with which saves the most lines, and how many it saves.
    *
    * Only the first items can be shared: a listing that amends another one adds its items after them, and their order
    * can matter, e.g. on the classpath. Listings that start with something else are written in full.
    *
    * @param linesCount
    *   of an item
    */
  def commonPrefix[T](listings: Seq[Seq[T]])(linesCount: T => Int): (Seq[T], Int) =
    listings.flatMap(_.inits.filter(_.nonEmpty)).distinct
      .map { prefix =>
        val users = listings.count(_.startsWith(prefix))
        prefix -> (prefix.map(linesCount).sum * (users - 1) - (listings.size - users))
      }
      .filter(_._2 > 0)
      .maxByOption(_._2)
      .getOrElse(Seq.empty -> 0)
}
