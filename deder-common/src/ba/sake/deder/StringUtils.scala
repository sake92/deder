package ba.sake.deder

object StringUtils {

  /** "Did you mean" candidates for a misspelled `attempt`: entries starting with it, else entries containing it,
    * else the nearest entries by edit distance, but only when they are close enough to be a plausible typo.
    */
  def recommend(attempt: String, allEntries: Seq[String]): Seq[String] = {
    val startingWith = allEntries.filter(_.startsWith(attempt)).sortBy(_.length)
    lazy val containing = allEntries.filter(_.contains(attempt)).sortBy(_.length)
    lazy val nearest = {
      val maxDistance = math.max(2, attempt.length / 3)
      val close = allEntries.map(entry => entry -> levenshtein(attempt, entry)).filter(_._2 <= maxDistance)
      if close.isEmpty then Seq.empty
      else {
        val minDistance = close.map(_._2).min
        close.filter(_._2 == minDistance).map(_._1)
      }
    }
    if startingWith.nonEmpty then startingWith.take(10)
    else if containing.nonEmpty then containing.take(10)
    else nearest.take(5)
  }

  private def levenshtein(s1: String, s2: String): Int = {
    val dists = (0 to s2.length).toList
    s1.foldLeft(dists) { (prevRow, s1Elem) =>
      prevRow.zip(prevRow.tail).zip(s2).scanLeft(prevRow.head + 1) { case (left, ((diag, up), s2Elem)) =>
        List(left + 1, up + 1, diag + (if (s1Elem == s2Elem) 0 else 1)).min
      }
    }.last
  }
}
