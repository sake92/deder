package ba.sake.deder.graalvm

import java.io.File
import java.util.zip.ZipFile
import scala.util.{Properties, Using}
import scala.jdk.CollectionConverters.*
import com.typesafe.scalalogging.StrictLogging
import ba.sake.tupson.{*, given}
import ba.sake.deder.coretasks.*
import ba.sake.deder.tasks.*
import ba.sake.deder.config.DederProject.{JavaModule, ModuleType}
import ba.sake.deder.core.{*, given}
import ba.sake.deder.deps.Dependency

object GraalVmNativeImageTasks {

  /** The arguments in the Java launcher's argument file format: one per line, quoted, with a backslash as the escape
    * character. native-image reads the same format.
    */
  private[graalvm] def argFileContent(args: Seq[String]): String =
    args
      .map(arg => "\"" + arg.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
      .mkString("", "\n", "\n")
}

class GraalVmNativeImageTasks(coreTasks: CoreTasks) extends StrictLogging {

  // Snapshot of https://github.com/oracle/graalvm-reachability-metadata published to Maven Central by
  // GraalVM Native Build Tools. Fetched through Coursier so configured repositories/mirrors/proxies apply.
  // The version comes from `graalvm.reachabilityMetadataVersion` (default set in DederProject.pkl).
  private def reachabilityMetadataDependency(version: String): String =
    s"org.graalvm.buildtools:graalvm-reachability-metadata:$version,classifier=repository,type=zip,ext=zip,intransitive"

  val graalvmHomeTask = ConfigValueTask[Option[os.Path]](
    name = "graalvmHome",
    supportedModuleTypes = Set(ModuleType.JAVA, ModuleType.SCALA),
    description = "GraalVM home used by native-image",
    category = "GraalVM",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule if m.graalvm != null =>
          Option(m.graalvm.graalvmHome)
            .map(ModulePaths.absolute(m, "graalvm.graalvmHome", _))
            .orElse(sys.env.get("GRAALVM_HOME").map(ModulePaths.absolute(m, "GRAALVM_HOME", _)))
        case _ => None
      }
    }
  )

  val nativeImageOptionsTask = ConfigValueTask[Seq[String]](
    name = "nativeImageOptions",
    supportedModuleTypes = Set(ModuleType.JAVA, ModuleType.SCALA),
    description = "Extra native-image options",
    category = "GraalVM",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule if m.graalvm != null => m.graalvm.nativeImageOptions.asScala.toSeq
        case _                                  => Seq.empty
      }
    }
  )

  val nativeIncludedResourcesOptionsTask = CachedTaskBuilder
    .make[Seq[String]](
      name = "nativeIncludedResourcesOptions",
      supportedModuleTypes = Set(ModuleType.JAVA, ModuleType.SCALA),
      category = "GraalVM"
    )
    .withDescription("native-image resource inclusion options")
    .withCacheVersion(1) // paths are quoted now
    .dependsOn(coreTasks.resourcesTask)
    .build { ctx =>
      val resourceDirs = ctx.depResults._1
      val resourceFiles = resourceDirs
        .map(_.absPath)
        .filter(os.isDir(_))
        .flatMap { dir =>
          os.walk(dir)
            .filter(os.isFile(_))
            .map(_.subRelativeTo(dir).toString)
            .filterNot(_.startsWith("META-INF/native-image"))
        }
        // the option takes regexes: a file name like `{{name}}.txt` or `a+b.txt` must match literally
        .map(java.util.regex.Pattern.quote)
      if resourceFiles.isEmpty then Seq.empty
      else Seq(s"-H:IncludeResources=${resourceFiles.mkString("|")}")
    }

  // Effective reachability metadata version, or None when disabled (or no `graalvm` section).
  val graalvmReachabilityMetadataVersionTask = ConfigValueTask[Option[String]](
    name = "graalvmReachabilityMetadataVersion",
    supportedModuleTypes = Set(ModuleType.JAVA, ModuleType.SCALA),
    description = "GraalVM reachability metadata version (None when disabled)",
    category = "GraalVM",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule if m.graalvm != null && m.graalvm.reachabilityMetadata =>
          Some(m.graalvm.reachabilityMetadataVersion)
        case _ => None
      }
    }
  )

  // One entry of <groupId>/<artifactId>/index.json (metadata repository 1.x layout).
  // An artifact marked `not-for-native-image` has a single entry without `metadata-version`.
  private case class ReachabilityMetadataVersionEntry(
      `metadata-version`: Option[String] = None,
      `tested-versions`: Seq[String] = Nil,
      `default-for`: Option[String] = None,
      latest: Boolean = false,
      requires: Seq[String] = Nil
  ) derives JsonRW

  val graalvmReachabilityMetadataOptionsTask = CachedTaskBuilder
    .make[Seq[String]](
      name = "graalvmReachabilityMetadataOptions",
      supportedModuleTypes = Set(ModuleType.JAVA, ModuleType.SCALA),
      category = "GraalVM"
    )
    .withDescription("Reachability metadata options for dependencies")
    // v1: reachability metadata repository 1.x layout (no root index, reachability-metadata.json files)
    .withCacheVersion(1)
    .dependsOn(coreTasks.allDependenciesTask)
    .dependsOn(coreTasks.moduleLibrariesTask)
    .dependsOn(graalvmReachabilityMetadataVersionTask)
    .build { ctx =>
      val (allDeps, moduleLibraries, metadataVersionOpt) = ctx.depResults
      metadataVersionOpt match
        case None                  => Seq.empty
        case Some(metadataVersion) => reachabilityMetadataOptions(ctx, allDeps, moduleLibraries, metadataVersion)
    }

  private def reachabilityMetadataOptions(
      ctx: TaskExecContext[?, ?],
      allDeps: Seq[Dependency],
      moduleLibraries: Seq[String],
      metadataVersion: String
  ): Seq[String] = {
    val metadataZip = ctx.dependencyResolver.fetchFile(
      Dependency.make(reachabilityMetadataDependency(metadataVersion), Properties.versionNumberString)
    )

    // Resolve all deps with Coursier to capture transitive coordinates too
    val resolvedCoords: Seq[(String, String, String)] =
      ctx.dependencyResolver.resolveTransitiveCoordinates(allDeps, Some(ctx.notifications), moduleLibraries)

    // Extracted dirs are keyed by snapshot version: the same library metadata-version can differ between
    // snapshots, and extraction skips existing dirs. Drop dirs of other snapshots so they don't pile up.
    val metadataRoot = ctx.out / "metadata"
    val snapshotDir = metadataRoot / os.SubPath(metadataVersion)
    if os.exists(metadataRoot) then os.list(metadataRoot).filter(_ != snapshotDir).foreach(os.remove.all(_))

    Using.resource(new ZipFile(metadataZip.toIO)) { zf =>
      // Pre-1.x snapshots have a root index.json and a different per-artifact layout.
      if zf.getEntry("index.json") != null then
        throw DederException(
          s"GraalVM reachability metadata $metadataVersion uses an unsupported (pre-1.x) layout. " +
            "Set graalvm.reachabilityMetadataVersion to 1.1.0 or newer, or remove it to use the default."
        )
      // Metadata for "group:artifact" lives in "group/artifact/"; there is no root index.
      val indexCache = scala.collection.mutable.Map.empty[String, Seq[ReachabilityMetadataVersionEntry]]
      def versionEntries(moduleCoord: String): Seq[ReachabilityMetadataVersionEntry] =
        indexCache.getOrElseUpdate(
          moduleCoord, {
            val directory = moduleCoord.replace(':', '/')
            Option(zf.getEntry(s"$directory/index.json")) match
              case Some(entry) =>
                new String(zf.getInputStream(entry).readAllBytes(), "UTF-8")
                  .parseJson[Seq[ReachabilityMetadataVersionEntry]]
              case None => Seq.empty
          }
        )

      // Same selection order as GraalVM Native Build Tools:
      // exact tested version, then `default-for` version regex, then the `latest` entry.
      // Required modules (from `requires`) have no version, so pass "" to fall back to latest.
      def selectEntry(moduleCoord: String, version: String): Option[ReachabilityMetadataVersionEntry] =
        val entries = versionEntries(moduleCoord).filter(_.`metadata-version`.isDefined)
        entries
          .find(_.`tested-versions`.contains(version))
          .orElse(entries.find(_.`default-for`.exists(pattern => version.matches(pattern))))
          .orElse(entries.find(_.latest))

      // Some entries ship no files (e.g. `override` entries that only disable Native Image's built-in metadata).
      def configDirFor(moduleCoord: String, entry: ReachabilityMetadataVersionEntry): Option[os.Path] =
        val directory = moduleCoord.replace(':', '/')
        val metadataVer = entry.`metadata-version`.get
        val prefix = s"$directory/$metadataVer/"
        val destDir = snapshotDir / os.SubPath(directory) / os.SubPath(metadataVer)
        Option.when(extractDirFromZip(zf, prefix, destDir))(destDir)

      val selected = resolvedCoords.flatMap { (org, name, version) =>
        val coord = s"$org:$name"
        selectEntry(coord, version).map(coord -> _)
      }
      val directDirs = selected.flatMap(configDirFor)
      // For each matched module, also include metadata for its `requires` (version-less, use latest)
      val requiredDirs = selected.flatMap { (_, entry) =>
        entry.requires.flatMap(reqCoord => selectEntry(reqCoord, "").flatMap(configDirFor(reqCoord, _)))
      }

      (directDirs ++ requiredDirs).distinct
        .map(dir => s"-H:ConfigurationFileDirectories=$dir")
    }
  }

  val graalvmNativeImageTask = CachedTaskBuilder
    .make[DederPath](
      name = "graalvmNativeImage",
      supportedModuleTypes = Set(ModuleType.JAVA, ModuleType.SCALA),
      category = "GraalVM"
    )
    .withDescription("Build a GraalVM native executable")
    // v1: result is a project-relative DederPath (was an absolute os.Path)
    .withCacheVersion(1)
    .dependsOn(coreTasks.runClasspathTask)
    .dependsOn(coreTasks.finalMainClassTask)
    .dependsOn(graalvmHomeTask)
    .dependsOn(nativeImageOptionsTask)
    .dependsOn(nativeIncludedResourcesOptionsTask)
    .dependsOn(graalvmReachabilityMetadataOptionsTask)
    .build { ctx =>
      val (
        runClasspath,
        finalMainClass,
        graalvmHome,
        nativeImageOptions,
        includedResourcesOptions,
        reachabilityMetadataOptions
      ) = ctx.depResults

      ctx.module match {
        case m: JavaModule if m.graalvm == null =>
          throw DederException(
            s"Module '${ctx.module.id}' does not have a 'graalvm' section in deder.pkl. " +
              "Add a 'graalvm { }' block to enable the graalvmNativeImage task."
          )
        case _ =>
      }

      val nativeImageTool = graalvmHome match {
        case Some(home) =>
          val toolName = if Properties.isWin then "native-image.cmd" else "native-image"
          val toolPath = home / "bin" / toolName
          if !os.exists(toolPath) then throw DederException(s"native-image tool not found at: $toolPath")
          toolPath
        case None =>
          throw DederException(
            "GraalVM home not configured. Set 'graalvm.graalvmHome' in deder.pkl " +
              "or set the GRAALVM_HOME environment variable (and restart the server)."
          )
      }

      val mainClass = finalMainClass.getOrElse(
        throw DederException(
          s"No main class found for module '${ctx.module.id}'. " +
            "Set 'mainClass' in deder.pkl."
        )
      )

      val executableName = "native-executable"
      val cp = runClasspath.map(_.toString).mkString(File.pathSeparator)
      val nativeImageArgs = nativeImageOptions ++
        reachabilityMetadataOptions ++
        includedResourcesOptions ++
        Seq("-cp", cp, mainClass, (ctx.out / executableName).toString)

      ctx.notifications.add(
        ServerNotification.logInfo(s"Running native-image for module '${ctx.module.id}'", Some(ctx.module.id))
      )

      val outputHandler = os.ProcessOutput.Readlines { line =>
        ctx.notifications.add(ServerNotification.logInfo(line, Some(ctx.module.id)))
      }
      // Passed in a file: on Windows, native-image.cmd runs in cmd.exe, which would interpret characters like `|`
      // and limits the length of the command line.
      val argFile = ctx.out / "native-image.args"
      os.write.over(argFile, GraalVmNativeImageTasks.argFileContent(nativeImageArgs), createFolders = true)
      logger.info(s"Executing command: $nativeImageTool ${nativeImageArgs.mkString(" ")}")
      os.proc(nativeImageTool, s"@$argFile").call(cwd = ctx.out, stdout = outputHandler, stderr = outputHandler)

      val ext = if Properties.isWin then ".exe" else ""
      val executable = ctx.out / s"${executableName}${ext}"
      if !os.exists(executable) then throw DederException(s"native-image produced no executable at: $executable")
      DederPath(executable)
    }

  val all: Seq[Task[?, ?, ?]] = Seq(
    graalvmHomeTask,
    nativeImageOptionsTask,
    nativeIncludedResourcesOptionsTask,
    graalvmReachabilityMetadataVersionTask,
    graalvmReachabilityMetadataOptionsTask,
    graalvmNativeImageTask
  )

  // Extracts all files under `prefix` inside the ZIP to `dest`; returns false if there are none.
  // No-op if `dest` already exists.
  // Extracts into a temp sibling first so an interrupted run never leaves a half-filled `dest`.
  // os.SubPath rejects absolute and ".." entry names, so entries cannot escape `dest`.
  private def extractDirFromZip(zf: ZipFile, prefix: String, dest: os.Path): Boolean =
    if os.exists(dest) then return true
    val entries = zf.entries().asScala.filter(e => !e.isDirectory && e.getName.startsWith(prefix)).toSeq
    if entries.isEmpty then return false
    val tmp = dest / os.up / s"${dest.last}.tmp"
    os.remove.all(tmp)
    os.makeDir.all(tmp)
    entries.foreach { entry =>
      val target = tmp / os.SubPath(entry.getName.stripPrefix(prefix))
      os.makeDir.all(target / os.up)
      Using.resource(zf.getInputStream(entry))(in => os.write(target, in))
    }
    os.move(tmp, dest)
    true
}
