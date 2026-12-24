package ba.sake.deder.importing.sbt

/** Sources that sbt's `sourceGenerators` made. Deder can't run the generators, so the files are copied next to the other
  * sources of the module.
  *
  * @param dirs
  *   source directories to add to each project
  * @param copies
  *   which files to copy where
  */
case class GeneratedSources(
    dirs: Map[GeneratedSources.Key, os.Path],
    copies: Map[os.Path, os.Path]
)

object GeneratedSources {

  case class Key(projectId: String, scalaVersion: String, isTest: Boolean)

  private case class Generated(key: Key, platform: String, files: Map[os.SubPath, os.Path], contents: Map[os.SubPath, String])

  /** @param groups
    *   exports that are in the same Deder module group, by its directory
    */
  def plan(groups: Seq[(os.Path, Seq[ExportedProjectExportFile])]): GeneratedSources = {
    val planned = for {
      (root, exports) <- groups
      isTest <- Seq(false, true)
      generated = exports.map(pe => generatedBy(pe, isTest)).filter(_.files.nonEmpty)
      (g, dirName) <- withDirNames(generated)
    } yield {
      val dir = root / "src_generated" / (if isTest then "test" else "main") / dirName
      (g.key -> dir, g.files.toSeq.map((relPath, file) => (dir / relPath) -> file))
    }
    GeneratedSources(
      dirs = planned.map(_._1).toMap,
      // by target, the same file can be generated for more platforms
      copies = planned.flatMap(_._2).toMap.map((target, source) => source -> target)
    )
  }

  private def generatedBy(pe: ExportedProjectExportFile, isTest: Boolean): Generated = {
    val dirs = (if isTest then pe.testManagedSourceDirs else pe.managedSourceDirs).map(os.Path(_))
    val files = (if isTest then pe.testManagedSources else pe.managedSources)
      .map(os.Path(_))
      .filter(f => Set("scala", "java").contains(f.ext) && os.isFile(f))
      .map { file =>
        val relPath = dirs.filter(file.startsWith).map(file.subRelativeTo).minByOption(_.segments.length)
        relPath.getOrElse(os.sub / file.last) -> file
      }
      .toMap
    Generated(
      Key(pe.id, pe.scalaVersion, isTest),
      if !pe.isFromMatrix then os.Path(pe.base).last.stripPrefix(".")
      else if SbtProjectAnalyzer.isScalaJs(pe) then "js"
      else if SbtProjectAnalyzer.isScalaNative(pe) then "native" else "jvm",
      files,
      files.map((relPath, file) => relPath -> os.read(file))
    )
  }

  /** Projects with the same generated files share a directory, usually there is one for each Scala version. */
  private def withDirNames(generated: Seq[Generated]): Seq[(Generated, os.SubPath)] = {
    val versions = generated.map(_.key.scalaVersion).distinct
    def binaryVersion(v: String) = if v.startsWith("3.") then "3" else v.split("\\.").take(2).mkString(".")
    val versionLabel: String => String =
      if versions.map(binaryVersion).distinct.size == versions.size then binaryVersion else identity
    val isSameEverywhere = generated.map(_.contents).distinct.size <= 1
    val isSameOnPlatforms = generated.groupBy(_.key.scalaVersion).values.forall(_.map(_.contents).distinct.size == 1)
    generated.map { g =>
      val version = s"scala-${versionLabel(g.key.scalaVersion)}"
      g -> (if isSameEverywhere then os.sub
            else if isSameOnPlatforms then os.sub / version
            else os.sub / s"${g.platform}-$version")
    }
  }
}
