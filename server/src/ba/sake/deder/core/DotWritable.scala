package ba.sake.deder.core

trait DotWritable[T]:
  def write(value: T): String

object DotWritable:
  given default[T]: DotWritable[T] = _ => ""
