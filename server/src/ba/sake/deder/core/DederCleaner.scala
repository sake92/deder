package ba.sake.deder.core

object DederCleaner {

  /** Walk dir tree and return total bytes. Returns 0 if dir doesn't exist. */
  def scanSize(dir: os.Path): Long =
    if os.exists(dir) then
      os.walk(dir).filter(os.isFile).map(os.size).sum
    else 0L

  /** Delete the directory. Returns bytes freed. Throws on failure. */
  def cleanDir(dir: os.Path): Long =
    val size = scanSize(dir)
    if os.exists(dir) then os.remove.all(dir)
    size

  /** Format bytes as human-readable string (e.g. "8.1 MB", "432 KB", "0 B"). */
  def humanReadable(bytes: Long): String =
    bytes match
      case b if b >= 1_000_000_000L => f"${b.toDouble / 1_000_000_000L}%.1f GB"
      case b if b >= 1_000_000L      => f"${b.toDouble / 1_000_000L}%.1f MB"
      case b if b >= 1_000L          => f"${b.toDouble / 1_000L}%.0f KB"
      case b                         => s"$b B"

  /** The line `deder clean` ends with, e.g. "✅ Cleaned 1 task. 2.0 MB freed". */
  def summary(successes: Int, failures: Int, bytes: Long, item: String): String =
    val sizeStr = humanReadable(bytes)
    def count(n: Int): String = if n == 1 then s"1 $item" else s"$n ${item}s"
    (successes, failures) match
      case (0, 0) => s"🔴 No ${item}s cleaned. $sizeStr freed"
      case (s, 0) => s"✅ Cleaned ${count(s)}. $sizeStr freed"
      case (0, f) => s"🔴 ${if f == 1 then s"1 $item" else s"All $f ${item}s"} failed. $sizeStr freed"
      case (s, f) => s"✅ Cleaned ${count(s)}, ${count(f)} failed. $sizeStr freed"
}
