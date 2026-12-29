package ba.sake.deder.config

/** Files of a Pkl project, and where its packages are cached. */
object PklProjectFiles {

  val ProjectFileName = "PklProject"
  val DepsFileName = "PklProject.deps.json"

  /** `pkl/` in Deder's global cache directory, see [[ba.sake.deder.plugin.internal.DederCacheDir]]. */
  val cacheDir: os.Path = ba.sake.deder.plugin.internal.DederCacheDir.pklPackages
}
