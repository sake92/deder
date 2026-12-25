package ba.sake.deder.plugin.internal

import java.nio.file.Paths

/** Deder's global cache directory, the same one the client uses (`ArtifactCache.cacheDir` in the client):
  * `$DEDER_CACHE` if set, otherwise the OS cache directory: `~/Library/Caches/Deder` on macOS,
  * `%LOCALAPPDATA%\Deder\cache` on Windows, `$XDG_CACHE_HOME/deder` (default `~/.cache/deder`) elsewhere.
  */
private[deder] object DederCacheDir {

  def default: os.Path =
    apply(sys.env, System.getProperty("os.name", ""), System.getProperty("user.home"))

  /** Where Pkl packages are cached. System property `deder.pklCacheDir` overrides it, for tests against rewritten
    * (fake) package hosts: packages are cached by their original URI, so a fake package would shadow the real one.
    */
  def pklPackages: os.Path =
    Option(System.getProperty("deder.pklCacheDir")).filter(_.nonEmpty).map(os.Path(_)).getOrElse(default / "pkl")

  def apply(env: Map[String, String], osName: String, userHome: String): os.Path = {
    def nonBlank(key: String) = env.get(key).map(_.trim).filter(_.nonEmpty)
    val os_ = osName.toLowerCase(java.util.Locale.ROOT)
    nonBlank("DEDER_CACHE") match {
      case Some(dir) => os.Path(Paths.get(dir).toAbsolutePath)
      case None if os_.startsWith("mac") || os_.startsWith("darwin") =>
        os.Path(userHome) / "Library" / "Caches" / "Deder"
      case None if os_.startsWith("windows") =>
        val base = nonBlank("LOCALAPPDATA").map(os.Path(_)).getOrElse(os.Path(userHome) / "AppData" / "Local")
        base / "Deder" / "cache"
      case None =>
        // the XDG spec says to ignore relative paths
        nonBlank("XDG_CACHE_HOME").filter(Paths.get(_).isAbsolute) match {
          case Some(xdg) => os.Path(xdg) / "deder"
          case None      => os.Path(userHome) / ".cache" / "deder"
        }
    }
  }
}
