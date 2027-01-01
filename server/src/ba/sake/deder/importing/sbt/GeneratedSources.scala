package ba.sake.deder.importing.sbt

/** Files that sbt's `sourceGenerators` and `resourceGenerators` made. Deder can't run the generators, so the files are
  * copied next to the other sources of the module.
  *
  * @param dirs
  *   source and resource directories to add to each project
  * @param copies
  *   files to copy, target -> source
  */
case class GeneratedSources(
    dirs: Map[GeneratedSources.Key, os.Path],
    copies: Map[os.Path, os.Path]
)

object GeneratedSources {

  case class Key(projectId: String, scalaVersion: String, configuration: String, isResource: Boolean = false)

  private case class Generated(key: Key, platform: String, files: Map[os.SubPath, os.Path], contents: Map[os.SubPath, Seq[Byte]])

  /** Exports that are in the same Deder module group, and its directory. */
  case class Group(name: String, root: os.Path, exports: Seq[ExportedProjectExportFile])

  def plan(groups: Seq[Group]): GeneratedSources = {
    val planned = for {
      Group(name, root, exports) <- groups
      // e.g. more matrices in the same directory, their files can be different
      isRootShared = groups.count(_.root == root) > 1
      configuration <- exports.flatMap(_.importedConfigurations).map(_.name).distinct
      isResource <- Seq(false, true)
      generated = exports.flatMap(pe => generatedBy(pe, configuration, isResource)).filter(_.files.nonEmpty)
      (g, dirName) <- withDirNames(generated)
    } yield {
      val generatedRoot = root / (if isResource then "resources_generated" else "src_generated")
      val dir = (if isRootShared then generatedRoot / name else generatedRoot) / (if configuration == "compile" then "main" else configuration) / dirName
      (g.key -> dir, g.files.toSeq.map((relPath, file) => (dir / relPath) -> file))
    }
    GeneratedSources(
      dirs = planned.map(_._1).toMap,
      // the same file can be generated for more platforms
      copies = planned.flatMap(_._2).toMap
    )
  }

  /** None if the project doesn't have the configuration. */
  private def generatedBy(pe: ExportedProjectExportFile, name: String, isResource: Boolean): Option[Generated] =
    pe.importedConfigurations.find(_.name == name).map(generatedBy(pe, _, isResource))

  private def generatedBy(pe: ExportedProjectExportFile, configuration: ConfigurationExport, isResource: Boolean): Generated = {
    val (exportedDirs, exportedFiles) =
      if isResource then (configuration.managedResourceDirs, configuration.managedResources)
      else (configuration.managedSourceDirs, configuration.managedSources)
    val dirs = exportedDirs.map(os.Path(_))
    val files = exportedFiles
      .map(os.Path(_))
      .filter(f => (isResource || Set("scala", "java").contains(f.ext)) && os.isFile(f))
      .map { file =>
        val dir = dirs.filter(file.startsWith).minByOption(_.segmentCount)
        dir.fold(os.sub / file.last)(d => generatorDir(d) / file.subRelativeTo(d)) -> file
      }
      .toMap
    Generated(
      Key(pe.id, pe.scalaVersion, configuration.name, isResource),
      if !pe.isFromMatrix then os.Path(pe.base).last.stripPrefix(".")
      else if SbtPlatforms.isScalaJs(pe) then "js"
      else if SbtPlatforms.isScalaNative(pe) then "native" else "jvm",
      files,
      files.map((relPath, file) => relPath -> comparableContent(file))
    )
  }

  /** `java.util.Properties` writes the current time in a comment, so the same properties can be in different files. */
  private def comparableContent(file: os.Path): Seq[Byte] = {
    val bytes = os.read.bytes(file)
    if file.ext == "properties" then
      String(bytes, "ISO-8859-1").linesIterator.filterNot(_.startsWith("#")).mkString("\n").getBytes("ISO-8859-1").toSeq
    else bytes.toSeq
  }

  /** `twirl` for `twirl/main`. It's kept because compiler options can have it, e.g. `-Wconf:src=twirl/.*:s`. */
  private def generatorDir(managedDir: os.Path): os.SubPath =
    managedDir.segments.toSeq.takeRight(2) match {
      case Seq("src_managed" | "resource_managed", _) => os.sub
      case Seq(name, "main" | "test")                 => os.sub / name
      case _                                          => os.sub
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
