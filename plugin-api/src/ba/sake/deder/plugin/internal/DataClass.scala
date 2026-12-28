package ba.sake.deder.plugin.internal

/** Equality of the plugin API's data types, which are not case classes so that they can get new fields. Internal: may
  * change in any release, do not use it in plugins.
  */
private[deder] trait DataClass {

  /** All fields, compared by `equals`. */
  protected def fields: Product

  final override def equals(other: Any): Boolean = other match {
    case that: DataClass => getClass == that.getClass && fields == that.fields
    case _               => false
  }

  final override def hashCode(): Int = fields.##
}
