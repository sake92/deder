package ba.sake.deder

import ba.sake.deder.plugin.internal.HashUtils

import java.nio.ByteBuffer
import scala.util.Using
import ba.sake.tupson.{JsonRW, toJson, given}

extension [T](value: T)(using hashable: Hashable[T]) {
  def hashStr: String = hashable.hashStr(value)
}

trait Hashable[T] {
  def hashStr(value: T): String
}

// Low-priority fallback: derive Hashable[T] from JsonRW[T] by hashing the JSON string.
// Instances defined directly in object Hashable (and in type companions) take priority.
private trait HashableLowPriority {
  given [T](using rw: JsonRW[T]): Hashable[T] with {
    def hashStr(value: T): String =
      val json = value.toJson(spaces = 0, sort = true) // canonical JSON for consistent hashing
      HashUtils.hashStr(json)
  }
}

object Hashable extends HashableLowPriority {

  def apply[T](using h: Hashable[T]): Hashable[T] = h

  given Hashable[Int] with {
    def hashStr(value: Int): String =
      HashUtils.hashStr(ByteBuffer.allocate(4).putInt(value).array())
  }

  given Hashable[String] with {
    def hashStr(value: String): String = HashUtils.hashStr(value)
  }

  given Hashable[Boolean] with {
    def hashStr(value: Boolean): String =
      HashUtils.hashStr(ByteBuffer.allocate(1).put((if value then 1 else 0).toByte).array())
  }

  given Hashable[os.Path] with {
    def hashStr(value: os.Path): String = HashUtils.hashPath(value)
  }

  given [T](using h: Hashable[T]): Hashable[Option[T]] with {
    def hashStr(value: Option[T]): String =
      value match {
        case Some(v) => h.hashStr(v)
        case None    => ""
      }
  }

  given [T](using h: Hashable[T]): Hashable[Seq[T]] with {
    def hashStr(value: Seq[T]): String = {
      val combinedHash = value.map(h.hashStr).mkString("-")
      HashUtils.hashStr(combinedHash)
    }
  }

  given [K: Hashable, V: Hashable]: Hashable[Map[K, V]] with {
    def hashStr(value: Map[K, V]): String = {
      val combinedHash = value.toSeq
        .sortBy(_._1.hashStr)
        .map { (k, v) =>
          s"${k.hashStr}=${v.hashStr}"
        }
        .mkString("-")
      HashUtils.hashStr(combinedHash)
    }
  }
}
