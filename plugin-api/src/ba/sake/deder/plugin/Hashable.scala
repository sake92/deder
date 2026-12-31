package ba.sake.deder.plugin

import java.nio.ByteBuffer
import ba.sake.tupson.{JsonRW, writeJson}
import ba.sake.deder.plugin.internal.HashUtils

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

  given stringHashable: Hashable[String] = HashUtils.hashStr(_)

  // The encodings below are part of every cache key: changing one invalidates the caches of all tasks using it.

  given intHashable: Hashable[Int] = value => HashUtils.hashStr(ByteBuffer.allocate(4).putInt(value).array())

  given longHashable: Hashable[Long] = value => HashUtils.hashStr(value.toString)

  given booleanHashable: Hashable[Boolean] =
    value => HashUtils.hashStr(ByteBuffer.allocate(1).put((if value then 1 else 0).toByte).array())

  /** Hashes the contents of the file or directory, recursively, but not the path itself. Missing paths hash to "". */
  given osPathHashable: Hashable[os.Path] = path => HashUtils.hashPath(path)

  given optionHashable[T](using hashable: Hashable[T]): Hashable[Option[T]] =
    value => value.fold("")(hashable.hash)

  given seqHashable[T](using hashable: Hashable[T]): Hashable[Seq[T]] =
    values => HashUtils.hashStr(values.map(hashable.hash).mkString("-"))

  given mapHashable[K, V](using keys: Hashable[K], values: Hashable[V]): Hashable[Map[K, V]] =
    map =>
      HashUtils.hashStr(
        map.toSeq.map((k, v) => (keys.hash(k), values.hash(v))).sortBy(_._1).map((k, v) => s"$k=$v").mkString("-")
      )

  given tuple2Hashable[A, B](using a: Hashable[A], b: Hashable[B]): Hashable[(A, B)] =
    value => HashUtils.hashStr(s"${a.hash(value._1)}-${b.hash(value._2)}")

  given tuple3Hashable[A, B, C](using a: Hashable[A], b: Hashable[B], c: Hashable[C]): Hashable[(A, B, C)] =
    value => HashUtils.hashStr(s"${a.hash(value._1)}-${b.hash(value._2)}-${c.hash(value._3)}")
}

sealed trait HashableLowPriority {

  /** Fallback: hashes the canonical JSON of the value. Streams it, results of tests can be hundreds of MB. */
  given jsonHashable[T](using jsonRW: JsonRW[T]): Hashable[T] =
    value => HashUtils.hashWritten(value.writeJson(_, spaces = 0, sort = true))
}
