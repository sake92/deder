package ba.sake.deder.plugin.internal

import java.nio.charset.StandardCharsets
import java.util.HexFormat
import scala.util.Using
import org.apache.commons.codec.digest.Blake3

/** Internal: may change in any release, do not use it in plugins.
  *
  * The one hashing implementation of Deder: the server and the plugin API both use it, so cache keys of core tasks and
  * plugin tasks are computed the same way. Changing it invalidates every cache.
  */
private[deder] object HashUtils {

  def hash(bytes: Array[Byte]): Array[Byte] = {
    val hasher = Blake3.initHash()
    hasher.update(bytes)
    val hashBytes = Array.ofDim[Byte](32)
    hasher.doFinalize(hashBytes)
    hashBytes
  }

  def hashStr(bytes: Array[Byte]): String =
    HexFormat.of().formatHex(hash(bytes))

  def hashStr(inputStream: java.io.InputStream): String = {
    val hasher = Blake3.initHash()
    val buffer = Array.ofDim[Byte](8192)
    var read = -1
    while ({ read = inputStream.read(buffer); read != -1 }) {
      hasher.update(buffer, 0, read)
    }
    val hashBytes = Array.ofDim[Byte](32)
    hasher.doFinalize(hashBytes)
    HexFormat.of().formatHex(hashBytes)
  }

  def hashStr(data: String): String =
    hashStr(data.getBytes(StandardCharsets.UTF_8))

  /** Hashes what `write` writes, without keeping it in memory. */
  def hashWritten(write: java.io.OutputStream => Unit): String = {
    val hasher = Blake3.initHash()
    write(new java.io.OutputStream {
      override def write(b: Int): Unit = hasher.update(Array(b.toByte))
      override def write(bytes: Array[Byte], offset: Int, length: Int): Unit = { hasher.update(bytes, offset, length); () }
    })
    val hashBytes = Array.ofDim[Byte](32)
    hasher.doFinalize(hashBytes)
    HexFormat.of().formatHex(hashBytes)
  }

  /** Hashes the contents of a file, or of a directory recursively. The path itself is not part of the hash, so moving
    * the project keeps caches valid. Missing paths hash to "".
    */
  def hashPath(path: os.Path): String =
    if !os.exists(path) then ""
    else if os.isFile(path) then Using.resource(os.read.inputStream(path))(hashStr)
    else if os.isDir(path) then {
      // Bind each child's leaf name to its recursive hash so renames that
      // preserve sibling sort order still change the directory hash.
      val childrenHashes = os.list(path, sort = true).map { child =>
        s"${child.last}=${hashPath(child)}"
      }
      hashStr(childrenHashes.mkString("-"))
    } else throw IllegalArgumentException(s"Cannot hash path: ${path}")
}
