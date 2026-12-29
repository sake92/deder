package ba.sake.deder.config

import ba.sake.deder.RepoRoot
/** The Deder config package from this repo, for tests that use it as a local Pkl project dependency. */
object LocalConfigPackage {

  val pklProject: os.Path = RepoRoot.path / "config" / "resources" / "ba" / "sake" / "deder" / "config" / "PklProject"

  /** A temp dir for a Pkl project that depends on [[pklProject]].
    *
    * It is under the repo, not in the system temp dir: on Windows those can be on different drives (CI has the repo on
    * `D:`, temp on `C:`), and Pkl then records the local dependency as an absolute path that it resolves as a URI with
    * scheme `d:` ("does not match any entry in the module allowlist").
    */
  def tempProjectDir(): os.Path = {
    val parent = RepoRoot.path / "tmp" / "pkl-tests"
    os.makeDir.all(parent)
    os.temp.dir(dir = parent, deleteOnExit = false)
  }
}
