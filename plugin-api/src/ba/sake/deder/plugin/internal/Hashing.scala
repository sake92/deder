package ba.sake.deder.plugin.internal

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat
import scala.util.Using

/** Internal: may change in any release, do not use it in plugins. */
object Hashing {

  def hashString(value: String): String =
    hashBytes(value.getBytes(StandardCharsets.UTF_8))

  def hashBytes(bytes: Array[Byte]): String =
    HexFormat.of().formatHex(newDigest().digest(bytes))

  def hashPath(path: os.Path): String =
    if !os.exists(path) then ""
    else hashString(s"$path=${hashContents(path)}")

  private def hashContents(path: os.Path): String =
    if os.isDir(path) then
      // bind each child's name to its hash, so renames change the directory hash
      hashString(os.list(path, sort = true).map(child => s"${child.last}=${hashContents(child)}").mkString("-"))
    else if os.isFile(path) then
      Using.resource(os.read.inputStream(path)) { in =>
        val digest = newDigest()
        val buffer = new Array[Byte](8192)
        var read = in.read(buffer)
        while read != -1 do {
          digest.update(buffer, 0, read)
          read = in.read(buffer)
        }
        HexFormat.of().formatHex(digest.digest())
      }
    else ""

  private def newDigest(): MessageDigest = MessageDigest.getInstance("SHA-256")
}
