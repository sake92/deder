package ba.sake.deder

/** The root of this repository. Tests start in the folder of their module, but fixtures and `tmp/` are found from here. */
object RepoRoot {
  val path: os.Path =
    Iterator
      .iterate(os.pwd)(_ / os.up)
      .takeWhile(_ != os.root)
      .find(dir => os.exists(dir / "config/resources/ba/sake/deder/config/DederProject.pkl"))
      .getOrElse(throw new IllegalStateException(s"Not inside the Deder repository: ${os.pwd}"))
}
