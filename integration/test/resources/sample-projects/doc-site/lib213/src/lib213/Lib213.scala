package lib213

/** Uses a compile-only type and kind-projector syntax in its API. A [[Missing]] link is only a Scaladoc warning. */
object Lib213 {
  trait Box[F[_]]
  def box: Box[Either[String, *]] = new Box[Either[String, *]] {}
  def pair: org.apache.commons.lang3.tuple.Pair[String, String] = null
}
