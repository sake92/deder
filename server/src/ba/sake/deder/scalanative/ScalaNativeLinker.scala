package ba.sake.deder.scalanative

import ba.sake.deder.core.{DederGlobals, ServerNotification, ServerNotificationsLogger}

import java.util.Optional
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import ba.sake.deder.scalanative.workerapi.{NativeLinkRequest, ScalaNativeWorker}

private[scalanative] class ScalaNativeLinker(
    worker: ScalaNativeWorker,
    notifications: ServerNotificationsLogger,
    moduleId: String
) {

  /** Config-driven link: applies all user settings verbatim, no overrides. */
  def link(
      nirPaths: Seq[os.Path],
      outputDir: os.Path,
      mainClass: Option[String],
      settings: ScalaNativeLinkerSettings
  ): os.Path = linkImpl(
    nirPaths = nirPaths,
    outputDir = outputDir,
    mainClass = mainClass,
    gc = settings.gc,
    mode = settings.mode,
    multithreading = settings.multithreading,
    lto = settings.lto,
    embedResources = settings.embedResources,
    linkStubs = settings.linkStubs,
    check = settings.check,
    checkFatalWarnings = settings.checkFatalWarnings,
    optimize = settings.optimize,
    targetTriple = settings.targetTriple,
    extraLinkingOptions = settings.nativeLinkingOptions,
    extraCompileOptions = settings.nativeCompileOptions,
    extraCOptions = settings.nativeCOptions,
    extraCppOptions = settings.nativeCppOptions,
    resourceIncludePatterns = settings.resourceIncludePatterns,
    resourceExcludePatterns = settings.resourceExcludePatterns,
    label = "Linking"
  )

  /** Fast/debug link: reads user config, then forces debug mode and disables LTO. */
  def linkFast(
      nirPaths: Seq[os.Path],
      outputDir: os.Path,
      mainClass: Option[String],
      settings: ScalaNativeLinkerSettings
  ): os.Path = linkImpl(
    nirPaths = nirPaths,
    outputDir = outputDir,
    mainClass = mainClass,
    gc = settings.gc,
    mode = "debug",
    multithreading = settings.multithreading,
    lto = "none",
    embedResources = settings.embedResources,
    linkStubs = settings.linkStubs,
    check = settings.check,
    checkFatalWarnings = settings.checkFatalWarnings,
    optimize = settings.optimize,
    targetTriple = settings.targetTriple,
    extraLinkingOptions = settings.nativeLinkingOptions,
    extraCompileOptions = settings.nativeCompileOptions,
    extraCOptions = settings.nativeCOptions,
    extraCppOptions = settings.nativeCppOptions,
    resourceIncludePatterns = settings.resourceIncludePatterns,
    resourceExcludePatterns = settings.resourceExcludePatterns,
    label = "Fast-linking"
  )

  /** Full/production link: reads user config, then forces release-full mode and full LTO. */
  def linkFull(
      nirPaths: Seq[os.Path],
      outputDir: os.Path,
      mainClass: Option[String],
      settings: ScalaNativeLinkerSettings
  ): os.Path = linkImpl(
    nirPaths = nirPaths,
    outputDir = outputDir,
    mainClass = mainClass,
    gc = settings.gc,
    mode = "release-full",
    multithreading = settings.multithreading,
    lto = "full",
    embedResources = settings.embedResources,
    linkStubs = settings.linkStubs,
    check = settings.check,
    checkFatalWarnings = settings.checkFatalWarnings,
    optimize = settings.optimize,
    targetTriple = settings.targetTriple,
    extraLinkingOptions = settings.nativeLinkingOptions,
    extraCompileOptions = settings.nativeCompileOptions,
    extraCOptions = settings.nativeCOptions,
    extraCppOptions = settings.nativeCppOptions,
    resourceIncludePatterns = settings.resourceIncludePatterns,
    resourceExcludePatterns = settings.resourceExcludePatterns,
    label = "Full-linking"
  )

  private def linkImpl(
      nirPaths: Seq[os.Path],
      outputDir: os.Path,
      mainClass: Option[String],
      gc: String,
      mode: String,
      multithreading: Option[Boolean],
      lto: String,
      embedResources: Boolean,
      linkStubs: Boolean,
      check: Boolean,
      checkFatalWarnings: Boolean,
      optimize: Boolean,
      targetTriple: Option[String],
      extraLinkingOptions: Seq[String],
      extraCompileOptions: Seq[String],
      extraCOptions: Seq[String],
      extraCppOptions: Seq[String],
      resourceIncludePatterns: Seq[String],
      resourceExcludePatterns: Seq[String],
      label: String
  ): os.Path = DederGlobals.withLinkPermit {
    notifications.add(ServerNotification.logInfo(s"$label scala-native binary...", Some(moduleId), source = Some("scalanative")))

    val request = NativeLinkRequest(
      nirPaths.map(_.toNIO).asJava,
      outputDir.toNIO,
      moduleId,
      Optional.ofNullable(mainClass.orNull),
      gc,
      mode,
      multithreading.map(Boolean.box).toJava,
      lto,
      embedResources,
      linkStubs,
      check,
      checkFatalWarnings,
      optimize,
      Optional.ofNullable(targetTriple.orNull),
      extraLinkingOptions.asJava,
      extraCompileOptions.asJava,
      extraCOptions.asJava,
      extraCppOptions.asJava,
      resourceIncludePatterns.asJava,
      resourceExcludePatterns.asJava
    )
    val binaryPath = worker.link(request, new ScalaNativeLinkLogger(notifications, moduleId))
    notifications.add(
      ServerNotification.logInfo(s"$label succeeded: " + binaryPath, Some(moduleId), source = Some("scalanative"))
    )
    os.Path(binaryPath)
  }
}
