package ba.sake.deder.scalajs

import java.util.Optional
import scala.jdk.CollectionConverters.*
import ba.sake.deder.core.{DederGlobals, ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.config.DederProject.ScalaJsModuleKind
import ba.sake.deder.scalajs.workerapi.*

private[scalajs] class ScalaJsLinker(worker: ScalaJsWorker, notifications: ServerNotificationsLogger, moduleId: String) {

  /** Config-driven link: applies all user settings verbatim, no overrides. */
  def link(
      irContainers: Seq[os.Path],
      outputDir: os.Path,
      testModule: Boolean,
      mainClass: Option[String],
      jsModuleKind: ScalaJsModuleKind,
      linkerConfig: ScalaJsLinkerSettings
  ): Seq[os.Path] =
    linkImpl(JsLinkMode.CONFIG, "Linking", irContainers, outputDir, testModule, mainClass, jsModuleKind, linkerConfig)

  /** Fast/debug link: reads user config, then overrides mode-specific flags for dev. */
  def linkFast(
      irContainers: Seq[os.Path],
      outputDir: os.Path,
      testModule: Boolean,
      mainClass: Option[String],
      jsModuleKind: ScalaJsModuleKind,
      linkerConfig: ScalaJsLinkerSettings
  ): Seq[os.Path] =
    linkImpl(JsLinkMode.FAST, "Fast-linking", irContainers, outputDir, testModule, mainClass, jsModuleKind, linkerConfig)

  /** Full/production link: reads user config, then overrides mode-specific flags for production. */
  def linkFull(
      irContainers: Seq[os.Path],
      outputDir: os.Path,
      testModule: Boolean,
      mainClass: Option[String],
      jsModuleKind: ScalaJsModuleKind,
      linkerConfig: ScalaJsLinkerSettings
  ): Seq[os.Path] =
    linkImpl(JsLinkMode.FULL, "Full-linking", irContainers, outputDir, testModule, mainClass, jsModuleKind, linkerConfig)

  private def linkImpl(
      linkMode: JsLinkMode,
      label: String,
      irContainers: Seq[os.Path],
      outputDir: os.Path,
      testModule: Boolean,
      mainClass: Option[String],
      jsModuleKind: ScalaJsModuleKind,
      cfg: ScalaJsLinkerSettings
  ): Seq[os.Path] = DederGlobals.withLinkPermit {
    notifications.add(ServerNotification.logInfo(s"$label scalajs module...", Some(moduleId), source = Some("scalajs")))
    val request = JsLinkRequest(
      irContainers.map(_.toNIO).asJava,
      outputDir.toNIO,
      linkMode,
      testModule,
      Optional.ofNullable(mainClass.orNull),
      // Worker API enums mirror Deder's config enums by constant name.
      JsModuleKind.valueOf(jsModuleKind.name()),
      JsModuleSplitStyle.valueOf(cfg.moduleSplitStyle),
      cfg.smallModulesFor.asJava,
      JsESVersion.valueOf(cfg.esVersion),
      cfg.sourceMap,
      cfg.optimizer,
      cfg.minify,
      cfg.productionMode,
      cfg.jsHeader,
      cfg.prettyPrint,
      cfg.jsOutputPattern,
      cfg.avoidClasses,
      cfg.avoidLetsAndConsts,
      cfg.checkIR,
      Optional.ofNullable(cfg.relativizeSourceMapBase.orNull),
      cfg.batchMode,
      cfg.maxConcurrentWrites.toInt,
      cfg.allowBigIntsForLongs,
      cfg.useWebAssembly
    )
    val publicModulePaths = worker.link(request, new DederScalaJsLogger(notifications, moduleId)).asScala.toSeq.map(outputDir / _)
    notifications.add(
      ServerNotification.logInfo(s"$label succeeded: " + publicModulePaths.mkString(", "), Some(moduleId), source = Some("scalajs"))
    )
    publicModulePaths
  }
}
