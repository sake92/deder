package ba.sake.deder

import ba.sake.deder.plugin.Hashable

/** `value.hashStr`: the content hash of a value, by its [[Hashable]] (the plugin API's, shared by core and plugin
  * tasks).
  */
extension [T](value: T)(using hashable: Hashable[T]) {
  def hashStr: String = hashable.hash(value)
}
