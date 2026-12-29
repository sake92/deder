package ba.sake.deder.core

import ba.sake.deder.config.DederProject.DederModule

/** Resolves paths from module settings in `deder.pkl`, with errors that name the module and the setting. */
object ModulePaths {

  /** Relative paths resolve from the module root, absolute paths are used as they are. */
  def resolve(module: DederModule, path: String): os.Path =
    os.Path(path, os.Path(module.root, DederGlobals.projectRootDir))

  /** Same as `resolve`, for paths that must be inside the project. */
  def resolveInProject(module: DederModule, setting: String, path: String): DederPath = {
    val resolved = resolve(module, path)
    if !resolved.startsWith(DederGlobals.projectRootDir) then
      throw DederException(
        s"Path `${path}` in `${setting}` of module `${module.id}` is outside the project: ${resolved}"
      )
    DederPath(resolved)
  }

  /** For paths that must be absolute, like JDK homes. `setting` can also be an environment variable. */
  def absolute(module: DederModule, setting: String, path: String): os.Path =
    if java.nio.file.Paths.get(path).isAbsolute then os.Path(path)
    else throw DederException(s"`${setting}` of module `${module.id}` must be an absolute path, but got: `${path}`")
}
