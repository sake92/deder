package ba.sake.deder.plugin

import scala.util.Using
import ba.sake.tupson.{JsonRW, toJson}
import ba.sake.deder.plugin.internal.Hashing

/** Hashes task results. Deder compares the hash of a task's result with the previous one to decide whether
  * dependent cached tasks must run again.
  *
  * Paths hash their file or directory contents. Types without an instance fall back to hashing their JSON, which for
  * paths is only their name: give such types an instance with [[Hashable.by]].
  */
trait Hashable[T] {
  def hash(value: T): String
}

object Hashable extends HashableLowPriority {

  def apply[T](using hashable: Hashable[T]): Hashable[T] = hashable

  /** Hashes a `T` by hashing the `U` it maps to, e.g. `Hashable.by[Report](r => (r.files, r.summary))`. */
  def by[T, U](f: T => U)(using hashable: Hashable[U]): Hashable[T] =
    value => hashable.hash(f(value))

  given stringHashable: Hashable[String] = Hashing.hashString(_)

  given intHashable: Hashable[Int] = value => Hashing.hashString(value.toString)

  given longHashable: Hashable[Long] = value => Hashing.hashString(value.toString)

  given booleanHashable: Hashable[Boolean] = value => Hashing.hashString(value.toString)

  /** Hashes the path together with the contents of the file or directory, recursively. Missing paths hash to "". */
  given osPathHashable: Hashable[os.Path] = path => Hashing.hashPath(path)

  given optionHashable[T](using hashable: Hashable[T]): Hashable[Option[T]] =
    value => value.fold("")(hashable.hash)

  given seqHashable[T](using hashable: Hashable[T]): Hashable[Seq[T]] =
    values => Hashing.hashString(values.map(hashable.hash).mkString("-"))

  given mapHashable[K, V](using keys: Hashable[K], values: Hashable[V]): Hashable[Map[K, V]] =
    map =>
      Hashing.hashString(
        map.toSeq.map((k, v) => s"${keys.hash(k)}=${values.hash(v)}").sorted.mkString("-")
      )

  given tuple2Hashable[A, B](using a: Hashable[A], b: Hashable[B]): Hashable[(A, B)] =
    value => Hashing.hashString(s"${a.hash(value._1)}-${b.hash(value._2)}")

  given tuple3Hashable[A, B, C](using a: Hashable[A], b: Hashable[B], c: Hashable[C]): Hashable[(A, B, C)] =
    value => Hashing.hashString(s"${a.hash(value._1)}-${b.hash(value._2)}-${c.hash(value._3)}")
}

sealed trait HashableLowPriority {

  /** Fallback: hashes the canonical JSON of the value. */
  given jsonHashable[T](using jsonRW: JsonRW[T]): Hashable[T] =
    value => Hashing.hashString(value.toJson(spaces = 0, sort = true))
}
