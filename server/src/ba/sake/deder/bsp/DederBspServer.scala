package ba.sake.deder.bsp

import java.io.File
import java.util.UUID
import java.util.concurrent.*
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import scala.util.Using
import scala.util.control.NonFatal
import scala.jdk.CollectionConverters.*
import com.typesafe.scalalogging.StrictLogging
import ch.epfl.scala.bsp4j.*
import io.opentelemetry.api.trace.StatusCode as OtelStatusCode
import ba.sake.deder.coretasks.*
import ba.sake.deder.project.*
import ba.sake.deder.tasks.*
import ba.sake.deder.core.{CompileResult as _, *}
import ba.sake.deder.config.DederProject
import ba.sake.deder.config.DederProject.DederModule
import ba.sake.deder.deps.{Dependency, DependencyJars, DependencyResolver}
import ba.sake.deder.config.DederProject.ModuleType
import ba.sake.deder.scalajs.ScalaJsTasks
import ba.sake.deder.scalanative.ScalaNativeTasks
import ba.sake.deder.testing.ForkedTests

class DederBspServer(
    coreTasks: CoreTasks,
    runTasks: RunTasks,
    scalaJsTasks: ScalaJsTasks,
    scalaNativeTasks: ScalaNativeTasks,
    projectState: DederProjectState,
    onExit: () => Unit
) extends BuildServer,
      JvmBuildServer,
      JavaBuildServer,
      ScalaBuildServer,
      CancelExtension,
      BspConnection,
      StrictLogging {

  import BspTargets.*

  // set by DederBspProxyServer
  var client: BuildClient = compiletime.uninitialized

  private var clientParams: Option[InitializeBuildParams] = None

  private val running = AtomicBoolean(true)

  // Per-module-keyed buffer for in-flight compilations.
  // Each InFlightCompilation is registered under EVERY module ID it covers,
  // so overlapping requests (including subsets like [A,B] vs [B]) are correctly buffered.
  private val inFlightCompilations = new ConcurrentHashMap[String, InFlightCompilation]

  // Compile, test and run requests that haven't finished. A request can execute tasks of many modules, and
  // `projectState.cancelRequest` stops only the current one.
  private val activeRequests = ConcurrentHashMap.newKeySet[ActiveRequest]()

  // to know when the client is done with the import
  private val runningRequests = AtomicInteger()
  @volatile private var lastRequestFinishedAt = System.nanoTime()

  private val notifications = BspNotifications(() => client, targetIdOf)

  private val diagnostics =
    BspDiagnostics(() => client, targetIdOf, () => withLastGoodState(_ => Set.empty[String])(visibleModuleIds))

  // Java JSON-RPC callbacks and CompletableFuture workers do not inherit Ox fork locals.
  private val projectContext = ProjectContext.requireCurrent

  override def cancelRequest(params: CancelRequestParams): Unit = {
    val originId: String = params.getId match {
      case e if e.isLeft  => e.getLeft
      case e if e.isRight => e.getRight.toString
    }
    logger.debug(s"BSP cancel request for originId: $originId")

    // Check pending (buffered) requests across all in-flight compilations
    inFlightCompilations.values().asScala.foreach { inFlight =>
      inFlight.pendingRequests.removeIf { pr =>
        if pr.originId == originId then
          val cancelled = new CompileResult(StatusCode.CANCELLED)
          cancelled.setOriginId(originId)
          pr.resultFuture.complete(cancelled)
          logger.debug(s"Cancelled buffered compile request for originId: $originId")
          true
        else false
      }
    }

    activeRequests.asScala.filter(_.originId == originId).foreach(_.cancel())

    // Also try to cancel the primary in-flight compilation
    projectState.cancelRequest(originId)
  }

  override def buildInitialize(params: InitializeBuildParams): CompletableFuture[InitializeBuildResult] =
    javaFuture("buildInitialize") {
      logger.debug(s"buildInitialize for params: ${params}")
      ensureRunning()
      clientParams = Some(params)
      val supportedLanguages = List("java", "scala")
      val capabilities = new BuildServerCapabilities()
      capabilities.setResourcesProvider(true)
      capabilities.setCompileProvider(new CompileProvider(supportedLanguages.asJava))
      capabilities.setRunProvider(new RunProvider(supportedLanguages.asJava))
      capabilities.setTestProvider(new TestProvider(supportedLanguages.asJava))
      // metals does debug stuff for us! https://github.com/scalameta/metals/issues/5928
      capabilities.setDebugProvider(new DebugProvider(Seq.empty.asJava))
      capabilities.setCanReload(true)
      capabilities.setBuildTargetChangedProvider(true)
      capabilities.setJvmCompileClasspathProvider(true)
      capabilities.setJvmRunEnvironmentProvider(true)
      capabilities.setJvmTestEnvironmentProvider(true)
      capabilities.setOutputPathsProvider(true)
      capabilities.setDependencySourcesProvider(true)
      capabilities.setDependencyModulesProvider(true)
      capabilities.setInverseSourcesProvider(true)
      val result = new InitializeBuildResult("deder-bsp", DederGlobals.version, "2.2.0-M2", capabilities)
      logger.debug(s"buildInitialize for params: ${params} return: ${result}")
      result
    }

  override def onBuildInitialized(): Unit = ProjectContext.run(projectContext) {
    traced("onBuildInitialized") {
      logger.debug(s"onBuildInitialized")
      ensureRunning()
      showPluginWarnings(projectState.pluginLoadWarnings)
      publishBuildProblems(projectState.buildProblems.all)
      // Trigger silent background compilation so compile errors appear as diagnostics
      // in the IDE without showing compile progress in the Metals status bar.
      // It locks the tasks of the module it compiles, so the requests of the import would wait for it.
      Thread.ofVirtual().name("bsp-compile-on-init").start(ProjectContext.runnable {
        awaitQuietClient()
        if running.get then compileAllModulesOnInit()
      })
    }
  }

  /** Waits until the client sends no requests for a moment, but not forever: `run` can take hours. */
  private def awaitQuietClient(): Unit = {
    val quietNanos = TimeUnit.SECONDS.toNanos(2)
    val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2)
    def isQuiet = runningRequests.get == 0 && System.nanoTime() - lastRequestFinishedAt > quietNanos
    lastRequestFinishedAt = System.nanoTime()
    while running.get && !isQuiet && System.nanoTime() < deadline do Thread.sleep(100)
  }

  override def workspaceReload(): CompletableFuture[Object] = javaFuture("workspaceReload") {
    logger.debug(s"workspaceReload")
    ensureRunning()
    // auto reloads on file changes, no action needed here
    ().asInstanceOf[Object]
  }

  override def workspaceBuildTargets(): CompletableFuture[WorkspaceBuildTargetsResult] =
    javaFuture("workspaceBuildTargets") {
      logger.debug("workspaceBuildTargets called")
      ensureRunning()
      projectState.reloadProject()
      // Report current config errors even when lastGood provides fallback targets
      projectState.readState(useLastGood = false).left.foreach { errorMessage =>
        client.onBuildShowMessage(
          new ShowMessageParams(MessageType.ERROR, s"Failed to load project config: ${errorMessage}")
        )
      }
      val buildTargets = projectState.readState(useLastGood = true) match {
        case Left(errorMessage) =>
          client.onBuildShowMessage(
            new ShowMessageParams(MessageType.ERROR, s"Failed to load project state: ${errorMessage}")
          )
          List.empty
        case Right(projectStateData) =>
          val visibleModuleIds =
            BspVisibleTargets.visibleModuleIds(projectStateData.projectConfig.modules.asScala.toSeq)
          projectStateData.projectConfig.modules.asScala
            .filter(module => visibleModuleIds.contains(module.id))
            .sortBy(m => (if m.id.contains("-jvm") then 0 else 1, m.id))
            .map(m => buildTarget(m, projectStateData, visibleModuleIds))
            .toList
      }
      val result = new WorkspaceBuildTargetsResult(buildTargets.asJava)
      logger.debug(s"workspaceBuildTargets return: ${result}")
      result
    }

  override def buildTargetSources(params: SourcesParams): CompletableFuture[SourcesResult] =
    javaFuture("buildTargetSources") {
      logger.debug(s"buildTargetSources for params: ${params}")
      ensureRunning()
      val sourcesItems = withLastGoodState(_ => List.empty) { projectStateData =>
        resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq).map { case (targetId, module) =>
          val moduleId = module.id
          val serverNotificationsLogger = notifications.logger()
          val sourceDirs = tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.sourcesTask)(Seq.empty)
          val sourceItems = sourceDirs.flatMap { srcDir =>
            val srcDirPath = srcDir.absPath
            val subPaths =
              if os.exists(srcDirPath) then
                os.walk(srcDirPath).map { srcFile =>
                  new SourceItem(
                    srcFile.toNIO.toUri.toString,
                    if (os.isDir(srcFile)) SourceItemKind.DIRECTORY else SourceItemKind.FILE,
                    false // generated
                  )
                }
              else List.empty
            List(new SourceItem(srcDirPath.toNIO.toUri.toString, SourceItemKind.DIRECTORY, false)) ++ subPaths
          }
          val sourcesItem = SourcesItem(targetId, sourceItems.asJava)
          sourcesItem.setRoots(sourceDirs.map(_.absPath.toNIO.toUri.toString).asJava)
          sourcesItem
        }
      }
      val result = new SourcesResult(sourcesItems.asJava)
      logger.debug(s"buildTargetSources for params: ${params} return: ${result}")
      result
    }

  override def buildTargetInverseSources(params: InverseSourcesParams): CompletableFuture[InverseSourcesResult] =
    javaFuture("buildTargetInverseSources") {
      logger.debug(s"buildTargetInverseSources for params: ${params}")
      ensureRunning()
      val serverNotificationsLogger = notifications.logger()
      val targetIds = withLastGoodState(_ => List.empty) { projectStateData =>
        val visibleIds = visibleModuleIds(projectStateData)
        val modules = projectStateData.tasksResolver.allModules.filter { m =>
          visibleIds.contains(m.id) && {
            val sourceDirs = tryExecuteTask(serverNotificationsLogger, m.id, coreTasks.sourcesTask)(Seq.empty)
            sourceDirs.exists { srcDir =>
              val srcDirUri = srcDir.absPath.toURI.toString
              params.getTextDocument.getUri.startsWith(srcDirUri)
            }
          }
        }
        modules.sortBy(m => if m.id.contains("-jvm") then 0 else 1).map(buildTargetId)
      }
      val result = InverseSourcesResult(targetIds.asJava)
      logger.debug(s"buildTargetInverseSources for params: ${params} return: ${result}")
      result
    }

  override def buildTargetResources(params: ResourcesParams): CompletableFuture[ResourcesResult] =
    javaFuture("buildTargetResources") {
      logger.debug(s"buildTargetResources for params: ${params}")
      ensureRunning()
      val resourcesItems = withLastGoodState(_ => List.empty) { projectStateData =>
        val serverNotificationsLogger = notifications.logger()
        resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq).flatMap { case (targetId, module) =>
          val moduleId = module.id
          val resourceDirs = tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.resourcesTask)(Seq.empty)
          resourceDirs.map { resourceDir =>
            val resourceDirPath = resourceDir.absPath
            val resourceItems =
              if os.exists(resourceDirPath) then
                os.walk(resourceDirPath).map { resourceFile =>
                  resourceFile.toNIO.toUri.toString
                }
              else List.empty
            ResourcesItem(targetId, resourceItems.asJava)
          }
        }
      }
      val result = new ResourcesResult(resourcesItems.asJava)
      logger.debug(s"buildTargetResources for params: ${params} return: ${result}")
      result
    }

  private def createCompileFuture(
      params: CompileParams,
      requestedModules: Set[String]
  ): CompletableFuture[CompileResult] =
    cancellableFuture("buildTargetCompile", ActiveRequest(params.getOriginId)) { request =>
      logger.debug(s"buildTargetCompile for params: ${params}")
      ensureRunning()
      val taskId = TaskId(s"compile-${UUID.randomUUID}")
      val taskStartParams = TaskStartParams(taskId)
      taskStartParams.setEventTime(System.currentTimeMillis())
      taskStartParams.setOriginId(params.getOriginId)
      taskStartParams.setMessage(s"Compiling modules: ${requestedModules.mkString(", ")}")
      client.onBuildTaskStart(taskStartParams)
      var allCompileSucceeded = true
      withLastGoodState(_ => allCompileSucceeded = false) { projectStateData =>
        for (_, module) <- resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq)
          if !request.cancelled
        do {
          val moduleId = module.id
          val subtaskId = TaskId(s"compile-${moduleId}-${UUID.randomUUID}")
          subtaskId.setParents(List(taskId.getId).asJava)
          logger.debug(s"buildTargetCompile subtaskId ${subtaskId}")
          val serverNotificationsLogger = notifications.logger(
            originId = Option(params.getOriginId),
            taskId = Some(subtaskId),
            moduleId = Some(moduleId)
          )
          val targetIdForRender = targetIdOf(moduleId).orNull
          // The TaskEvaluationException catch below synthesizes a CompileResult without a
          // diagnostics picture (diagnostics = Nil); rendering it would wipe all previously
          // published diagnostics for the module, hiding real code errors. Skip rendering then.
          var isSynthesizedFailure = false
          val (compileResult, fromCache) =
            try {
              executeCompileTask(serverNotificationsLogger, moduleId, params.getOriginId)
            } catch {
              case _: TaskEvaluationException =>
                isSynthesizedFailure = true
                val classesDir = DederPath(DederGlobals.classesDir(moduleId))
                (ba.sake.deder.core.CompileResult(classesDir, errors = 1, warnings = 0, sourceCount = 0), false)
            }
          if fromCache then {
            // compiler was skipped -> no live notifications fired -> replay the full picture.
            val startP = TaskStartParams(subtaskId)
            startP.setEventTime(System.currentTimeMillis())
            startP.setOriginId(params.getOriginId)
            startP.setMessage(s"Compiling ${moduleId} (cached) ...")
            startP.setDataKind(TaskStartDataKind.COMPILE_TASK)
            startP.setData(new CompileTask(targetIdForRender))
            client.onBuildTaskStart(startP)

            diagnostics.publishCompileResult(moduleId, compileResult, targetIdForRender)

            val cStatus = if compileResult.errors == 0 then StatusCode.OK else StatusCode.ERROR
            val finishP = TaskFinishParams(subtaskId, cStatus)
            finishP.setEventTime(System.currentTimeMillis())
            finishP.setOriginId(params.getOriginId)
            finishP.setMessage(s"Finished compiling ${moduleId}")
            finishP.setDataKind(TaskFinishDataKind.COMPILE_REPORT)
            finishP.setData(new CompileReport(targetIdForRender, compileResult.errors, compileResult.warnings))
            client.onBuildTaskFinish(finishP)
          } else if targetIdForRender != null && !isSynthesizedFailure then {
            // Live path already streamed start/diagnostics/finish via notifications. Finalize with
            // the complete map so warnings on files an incremental compile didn't recompile (and
            // that CompileStarted reset) are restored.
            diagnostics.publishCompileResult(moduleId, compileResult, targetIdForRender)
          }
          if compileResult.errors > 0 then allCompileSucceeded = false
        }
      }
      val status =
        if request.cancelled then StatusCode.CANCELLED
        else if allCompileSucceeded then StatusCode.OK
        else StatusCode.ERROR
      val taskFinishParams = TaskFinishParams(taskId, status)
      taskFinishParams.setEventTime(System.currentTimeMillis())
      taskFinishParams.setOriginId(params.getOriginId)
      taskFinishParams.setMessage(s"Finished compiling modules: ${requestedModules.mkString(", ")}")
      client.onBuildTaskFinish(taskFinishParams)
      val result = new CompileResult(status)
      result.setOriginId(params.getOriginId)
      logger.debug(s"buildTargetCompile for params ${params} return: ${result}")
      result
    }

  private def registerFanOut(
      compileFuture: CompletableFuture[CompileResult],
      inFlight: InFlightCompilation
  ): Unit =
    compileFuture.whenComplete { (result, ex) =>
      inFlight.modulesBeingCompiled.foreach { modId =>
        inFlightCompilations.remove(modId, inFlight)
      }
      inFlight.finish().foreach { pr =>
        if ex != null then pr.resultFuture.completeExceptionally(ex)
        else if result.getStatusCode == StatusCode.CANCELLED && running.get then
          // only the other request was cancelled, this one still needs a compilation
          buildTargetCompile(pr.params).whenComplete { (res, err) =>
            if err != null then pr.resultFuture.completeExceptionally(err)
            else pr.resultFuture.complete(res)
          }
        else {
          val copy = new CompileResult(result.getStatusCode)
          copy.setOriginId(pr.originId)
          pr.resultFuture.complete(copy)
        }
      }
    }

  override def buildTargetCompile(params: CompileParams): CompletableFuture[CompileResult] = {
    if params.getTargets.isEmpty then {
      val future = javaFuture("buildTargetCompile", Option(params.getOriginId)) {
        logger.debug(s"buildTargetCompile for params: ${params}")
        ensureRunning()
        val compileResult = new CompileResult(StatusCode.OK)
        compileResult.setOriginId(params.getOriginId)
        compileResult
      }
      return future
    }

    val requestedModules = params.getTargets.asScala.map(_.moduleId).toSet

    // Check if any requested module has an in-flight compilation
    val inFlightEntries: Set[InFlightCompilation] = requestedModules.flatMap { modId =>
      Option(inFlightCompilations.get(modId))
    }

    // Remove stale entries (compileFuture already done)
    inFlightEntries.filter(_.compileFuture.isDone).foreach { stale =>
      stale.modulesBeingCompiled.foreach { modId =>
        inFlightCompilations.remove(modId, stale)
      }
    }
    val activeEntries = inFlightEntries.filter(!_.compileFuture.isDone)

    if requestedModules.subsetOf(activeEntries.flatMap(_.modulesBeingCompiled)) then {
      // All requested modules are covered by in-flight compilations — buffer this request
      // All in-flight entries covering these modules point to the same InFlightCompilation object
      val inFlight = activeEntries.head
      val pendingFuture = new CompletableFuture[CompileResult]()
      if inFlight.addPending(PendingRequest(params, pendingFuture)) then pendingFuture
      else buildTargetCompile(params)
    } else {
      // No or partial overlap — start a new compilation (a partial overlap will block on TaskInstance locks)
      val compileFuture = createCompileFuture(params, requestedModules)
      val inFlight = InFlightCompilation(
        requestedModules,
        params.getOriginId,
        compileFuture,
        new ConcurrentLinkedQueue[PendingRequest]()
      )
      requestedModules.foreach { modId =>
        inFlightCompilations.put(modId, inFlight)
      }
      registerFanOut(compileFuture, inFlight)
      compileFuture
    }
  }

  override def buildTargetCleanCache(params: CleanCacheParams): CompletableFuture[CleanCacheResult] =
    javaFuture("buildTargetCleanCache") {
      logger.debug(s"buildTargetCleanCache for params: ${params}")
      ensureRunning()
      withLastGoodState(_ => CleanCacheResult(false)) { projectStateData =>
        val cleaned = resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq).forall {
          case (_, module) =>
            val moduleId = module.id
            projectState.cleanModules(Seq(moduleId), _ => ())
        }
        val result = CleanCacheResult(cleaned)
        logger.debug(s"buildTargetCleanCache for params ${params} return: ${result}")
        result
      }
    }

  // list of dependencies(maven)
  override def buildTargetDependencyModules(
      params: DependencyModulesParams
  ): CompletableFuture[DependencyModulesResult] = javaFuture("buildTargetDependencyModules") {
    logger.debug(s"buildTargetDependencyModules for params: ${params}")
    ensureRunning()
    val items = withLastGoodState(_ => List.empty) { projectStateData =>
      val serverNotificationsLogger = notifications.logger()
      resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq).map { case (targetId, module) =>
        val moduleId = module.id
        try {
          // same dependencies as on the classpath, see dependencyJarsTask
          val dependencies =
            tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.mandatoryDependenciesTask)(Seq.empty) ++
              tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.allDependenciesTask)(Seq.empty)
          val fetchRes = projectStateData.dependencyResolver.fetch(
            dependencies,
            replacedLibraries = tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.moduleLibrariesTask)(Seq.empty)
          )
          val depsWithFiles = DependencyResolver.withArtifactFiles(
            fetchRes.getDependencies.asScala.toSeq,
            fetchRes.getFiles.asScala.map(f => os.Path(f.toPath)).toSeq
          )
          val depItems = depsWithFiles.map { case (dep, file) =>
            val mavenDependencyModuleArtifact = MavenDependencyModuleArtifact(file.toNIO.toUri.toString)
            if dep.getPublication != null then
              mavenDependencyModuleArtifact.setClassifier(dep.getPublication.getClassifier)
            val mavenDependencyModule = MavenDependencyModule(
              dep.getModule.getOrganization,
              dep.getModule.getName,
              dep.getVersion,
              List(mavenDependencyModuleArtifact).asJava
            )
            val depModule = DependencyModule(dep.getModule.getName, dep.getVersion)
            depModule.setDataKind(DependencyModuleDataKind.MAVEN)
            depModule.setData(mavenDependencyModule)
            depModule
          }
          DependencyModulesItem(targetId, depItems.asJava)
        } catch {
          case NonFatal(e) =>
            logger.error(s"buildTargetDependencyModules failed for module $moduleId", e)
            DependencyModulesItem(targetId, List.empty.asJava)
        }
      }
    }
    val result = DependencyModulesResult(items.asJava)
    logger.debug(s"buildTargetDependencyModules for params ${params} return: ${result}")
    result
  }

  // source jars of dependencies
  override def buildTargetDependencySources(
      params: DependencySourcesParams
  ): CompletableFuture[DependencySourcesResult] = javaFuture("buildTargetDependencySources") {
    logger.debug(s"buildTargetDependencySources for params ${params}")
    ensureRunning()
    val items = withLastGoodState(_ => List.empty) { projectStateData =>
      val serverNotificationsLogger = notifications.logger()
      resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq).map { case (targetId, module) =>
        val moduleId = module.id
        val sourceArtifactFiles =
          tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.depSourcesTask)(DependencyJars(Seq.empty)).files
            .map(_.toNIO.toUri.toString)
        DependencySourcesItem(targetId, sourceArtifactFiles.asJava)
      }
    }
    val result = DependencySourcesResult(items.asJava)
    logger.debug(s"buildTargetDependencySources for params ${params} return: ${result}")
    result
  }

  // hidden/ignored/output dirs
  override def buildTargetOutputPaths(params: OutputPathsParams): CompletableFuture[OutputPathsResult] =
    javaFuture("buildTargetOutputPaths") {
      logger.debug(s"buildTargetOutputPaths for params ${params}")
      ensureRunning()
      val modulesItems = withLastGoodState(_ => Seq.empty) { projectStateData =>
        val excludedDirNames = FileWatchUtils.bspExcludedDirNames
        val outputPathsItems =
          for dirName <- excludedDirNames
          yield OutputPathItem(DederPath(dirName).absPath.toNIO.toUri.toString, OutputPathItemKind.DIRECTORY)
        for (targetId, _) <- resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq)
        yield OutputPathsItem(targetId, outputPathsItems.asJava)
      }
      val result = new OutputPathsResult(modulesItems.asJava)
      logger.debug(s"buildTargetOutputPaths for params ${params} return: ${result}")
      result
    }

  override def buildTargetJavacOptions(params: JavacOptionsParams): CompletableFuture[JavacOptionsResult] =
    javaFuture("buildTargetJavacOptions") {
      logger.debug(s"buildTargetJavacOptions for params ${params}")
      ensureRunning()
      val javacOptionsItems = withLastGoodState(_ => List.empty) { projectStateData =>
        val serverNotificationsLogger = notifications.logger()
        resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq).flatMap { case (targetId, module) =>
          val moduleId = module.id
          val classesDir = DederGlobals.classesDir(moduleId).toNIO.toUri.toString
          val semanticdbDir = DederGlobals.semanticdbDir(moduleId)
          val javacOptions = tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.javacOptionsTask)(Seq.empty)
          val javacAnnotationProcessors =
            tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.javacAnnotationProcessorsTask) {
              // e.g. a module used as a processor doesn't compile: keep the other processors
              tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.javacAnnotationProcessorJarsTask)(
                DependencyJars(Seq.empty)
              )
            }.files
          val finalJavacOptions = javacOptions ++
            Seq(
              "-processorpath",
              javacAnnotationProcessors.map(_.toString).mkString(File.pathSeparator),
              s"-Xplugin:semanticdb -sourceroot:${DederGlobals.projectRootDir} -targetroot:${semanticdbDir} -build-tool:sbt"
            )
          val compileClasspath =
            tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.compileClasspathTask)(Seq.empty)
              .map(_.toNIO.toUri.toString)
              .toList
          // logger.debug(s"compileClasspath for ${moduleId} : ${compileClasspath}")
          val javacOptionsItem =
            new JavacOptionsItem(targetId, finalJavacOptions.asJava, compileClasspath.asJava, classesDir)
          List(javacOptionsItem)
        }
      }
      val result = JavacOptionsResult(javacOptionsItems.asJava)
      logger.debug(s"buildTargetJavacOptions for params ${params} return: ${result}")
      result
    }

  override def buildTargetScalaMainClasses(
      params: ScalaMainClassesParams
  ): CompletableFuture[ScalaMainClassesResult] = javaFuture("buildTargetScalaMainClasses", Option(params.getOriginId)) {
    logger.debug(s"buildTargetScalaMainClasses for params ${params}")
    ensureRunning()
    val items = withLastGoodState(_ => List.empty) { projectStateData =>
      val serverNotificationsLogger = notifications.logger()
      resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq).map { case (targetId, module) =>
        val moduleId = module.id
        val jvmOptions = tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.jvmOptionsTask)(Seq.empty)
        val mainClasses = tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.bspMainClassesTask)(Seq.empty)
        val scalaMainClasses = mainClasses.map { mc =>
          ScalaMainClass(mc, List.empty.asJava, jvmOptions.asJava)
        }
        ScalaMainClassesItem(targetId, scalaMainClasses.asJava)
      }
    }
    val result = ScalaMainClassesResult(items.asJava)
    result.setOriginId(params.getOriginId)
    logger.debug(s"buildTargetScalaMainClasses for params ${params} return: ${result}")
    result
  }

  override def buildTargetScalaTestClasses(
      params: ScalaTestClassesParams
  ): CompletableFuture[ScalaTestClassesResult] = javaFuture("buildTargetScalaTestClasses", Option(params.getOriginId)) {
    logger.debug(s"buildTargetScalaTestClasses for params ${params}")
    ensureRunning()
    val items = withLastGoodState(_ => List.empty) { projectStateData =>
      val visibleTargets = resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq)
      val testModuleIds = projectStateData.projectConfig.modules.asScala.collect {
        case m: DederProject.ScalaTestModule => m.id
        case m: DederProject.JavaTestModule  => m.id
      }
      val serverNotificationsLogger = notifications.logger()
      visibleTargets.filter((_, module) => testModuleIds.contains(module.id)).flatMap { case (targetId, module) =>
        val moduleId = module.id
        try {
          val frameworkTests = tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.testClassesTask)(Seq.empty)
          frameworkTests.map { ft =>
            val item = ScalaTestClassesItem(targetId, ft.testClasses.map(_.className).asJava)
            item.setFramework(ft.frameworkName)
            item
          }
        } catch {
          case e: TaskEvaluationException =>
            // module failed to compile for example
            List.empty
        }
      }
    }
    val result = ScalaTestClassesResult(items.asJava)
    logger.debug(s"buildTargetScalaTestClasses for params ${params} return: ${result}")
    result
  }

  override def buildTargetScalacOptions(params: ScalacOptionsParams): CompletableFuture[ScalacOptionsResult] =
    javaFuture("buildTargetScalacOptions") {
      logger.debug(s"buildTargetScalacOptions for params ${params}")
      ensureRunning()
      val scalacOptionsItems = withLastGoodState(_ => List.empty) { projectStateData =>
        val serverNotificationsLogger = notifications.logger()
        resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq).flatMap { case (targetId, module) =>
          val moduleId = module.id
          val scalaVersion = executeTask(serverNotificationsLogger, moduleId, coreTasks.scalaVersionTask)
          val scalacOptions =
            tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.scalacOptionsTask)(Seq.empty)
          val semanticdbDir = DederGlobals.semanticdbDir(moduleId)
          val scalacPlugins =
            tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.scalacPluginsTask) {
              // e.g. a module used as a plugin doesn't compile: keep the other plugins
              tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.scalacPluginJarsTask)(
                DependencyJars(Seq.empty)
              )
            }.files
          val semanticdbOptions =
            if scalaVersion.startsWith("3.") then
              scalacPlugins.map(p => s"-Xplugin:${p.toString}") ++
                Seq(
                  "-Xsemanticdb",
                  "-sourceroot",
                  DederGlobals.projectRootDir.toString,
                  "-semanticdb-target",
                  semanticdbDir.toString
                )
            else
              val scalaSemanticdbVersion =
                executeTask(serverNotificationsLogger, moduleId, coreTasks.scalaSemanticdbVersionTask)
              val semanticdbScalacJar = projectStateData.dependencyResolver.fetchFiles(
                Seq(Dependency.make(s"org.scalameta:::semanticdb-scalac:${scalaSemanticdbVersion}", scalaVersion))
              )
              val allScalacPlugins = scalacPlugins ++ semanticdbScalacJar
              Seq(
                "-Yrangepos",
                s"-P:semanticdb:sourceroot:${DederGlobals.projectRootDir}",
                s"-P:semanticdb:targetroot:${semanticdbDir}"
              ) ++
                allScalacPlugins.map(p => s"-Xplugin:${p.toString}")
          val finalScalacOptions = scalacOptions ++ semanticdbOptions
          val compileClasspath =
            tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.compileClasspathTask)(Seq.empty)
              .map(_.toNIO.toUri.toString)
              .toList
          val classesDir = DederGlobals.classesDir(moduleId).toNIO.toUri.toString
          val scalacOptionsItem =
            ScalacOptionsItem(targetId, finalScalacOptions.asJava, compileClasspath.asJava, classesDir)
          List(scalacOptionsItem)
        }
      }
      val result = ScalacOptionsResult(scalacOptionsItems.asJava)
      logger.debug(s"buildTargetScalacOptions for params ${params} return: ${result}")
      result
    }

  override def buildTargetJvmCompileClasspath(
      params: JvmCompileClasspathParams
  ): CompletableFuture[JvmCompileClasspathResult] = javaFuture("buildTargetJvmCompileClasspath") {
    logger.debug(s"buildTargetJvmCompileClasspath for params ${params}")
    ensureRunning()
    val items = withLastGoodState(_ => List.empty) { projectStateData =>
      val serverNotificationsLogger = notifications.logger()
      resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq).map { case (targetId, module) =>
        val moduleId = module.id
        val compileClasspath =
          tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.compileClasspathTask)(Seq.empty)
            .map(_.toNIO.toUri.toString)
            .toList
        JvmCompileClasspathItem(targetId, compileClasspath.asJava)
      }
    }
    val result = JvmCompileClasspathResult(items.asJava)
    logger.debug(s"buildTargetJvmCompileClasspath for params ${params} return: ${result}")
    result
  }

  override def buildTargetJvmRunEnvironment(
      params: JvmRunEnvironmentParams
  ): CompletableFuture[JvmRunEnvironmentResult] =
    javaFuture("buildTargetJvmRunEnvironment", Option(params.getOriginId)) {
      logger.debug(s"buildTargetJvmRunEnvironment for params ${params}")
      ensureRunning()
      val items = withLastGoodState(_ => List.empty) { projectStateData =>
        val serverNotificationsLogger = notifications.logger()
        resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq).map { case (targetId, module) =>
          val moduleId = module.id
          val mainClasses = tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.bspMainClassesTask)(Seq.empty)
          val classpath =
            tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.runClasspathTask)(Seq.empty)
              .map(_.toNIO.toUri.toString)
              .toList
          val jvmOptions = tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.jvmOptionsTask)(Seq.empty)
          val workingDirectory = DederGlobals.projectRootDir.toNIO.toUri.toString
          val environmentVariables = moduleForkEnv(module)
          val item = JvmEnvironmentItem(
            targetId,
            classpath.asJava,
            jvmOptions.asJava,
            workingDirectory,
            environmentVariables.asJava
          )
          val mainClassItems = mainClasses.map { mainClass =>
            val args = List.empty[String] // TODO
            JvmMainClass(mainClass, args.asJava)
          }
          item.setMainClasses(mainClassItems.asJava)
          item

        }
      }
      val result = JvmRunEnvironmentResult(items.asJava)
      logger.debug(s"buildTargetJvmRunEnvironment for params ${params} return: ${result}")
      result
    }

  override def buildTargetJvmTestEnvironment(
      params: JvmTestEnvironmentParams
  ): CompletableFuture[JvmTestEnvironmentResult] =
    javaFuture("buildTargetJvmTestEnvironment", Option(params.getOriginId)) {
      logger.debug(s"buildTargetJvmTestEnvironment for params ${params}")
      ensureRunning()
      val items = withLastGoodState(_ => List.empty) { projectStateData =>
        val serverNotificationsLogger = notifications.logger()
        resolveVisibleTargets(projectStateData, params.getTargets.asScala.toSeq).map { case (targetId, module) =>
          val moduleId = module.id
          val testClasses =
            tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.testClassesTask)(Seq.empty)
          val classpath =
            tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.runClasspathTask)(Seq.empty)
              .map(_.toNIO.toUri.toString)
              .toList
          val jvmOptions = tryExecuteTask(serverNotificationsLogger, moduleId, coreTasks.jvmOptionsTask)(Seq.empty)
          val workingDirectory = ForkedTests.workingDir(module).toNIO.toUri.toString
          val environmentVariables = moduleForkEnv(module)
          val item = JvmEnvironmentItem(
            targetId,
            classpath.asJava,
            jvmOptions.asJava,
            workingDirectory,
            environmentVariables.asJava
          )
          val testClassItems = testClasses.flatMap { ft =>
            ft.testClasses.map { test =>
              val args = List.empty[String]
              JvmMainClass(test.className, args.asJava)
            }
          }
          item.setMainClasses(testClassItems.asJava)
          item
        }
      }
      val result = JvmTestEnvironmentResult(items.asJava)
      logger.debug(s"buildTargetJvmTestEnvironment for params ${params} return: ${result}")
      result
    }

  override def buildTargetRun(params: RunParams): CompletableFuture[RunResult] =
    cancellableFuture("buildTargetRun", RunningApp(params.getOriginId)) { app =>
      logger.debug(s"buildTargetRun for params ${params}")
      ensureRunning()
      val targetModuleId = params.getTarget.moduleId
      val taskId = TaskId(s"run-${UUID.randomUUID}")
      val taskStartParams = TaskStartParams(taskId)
      taskStartParams.setEventTime(System.currentTimeMillis())
      taskStartParams.setOriginId(params.getOriginId)
      taskStartParams.setMessage(s"Running ${targetModuleId}")
      client.onBuildTaskStart(taskStartParams)
      val status = withLastGoodState(_ => StatusCode.ERROR)(runApp(params, app, taskId, _))
      val taskFinishParams = TaskFinishParams(taskId, status)
      taskFinishParams.setEventTime(System.currentTimeMillis())
      taskFinishParams.setOriginId(params.getOriginId)
      taskFinishParams.setMessage(s"Finished running ${targetModuleId}")
      client.onBuildTaskFinish(taskFinishParams)
      val result = RunResult(status)
      result.setOriginId(params.getOriginId)
      logger.debug(s"buildTargetRun for params ${params} return: ${result}")
      result
    }

  private def runApp(
      params: RunParams,
      app: RunningApp,
      taskId: TaskId,
      projectStateData: DederProjectStateData
  ): StatusCode = {
    val module = resolveVisibleTarget(projectStateData, params.getTarget)
    // its own id: when the compilation finishes, the app is only about to start
    val compileTaskId = TaskId(s"compile-${module.id}-${UUID.randomUUID}")
    compileTaskId.setParents(List(taskId.getId).asJava)
    val serverNotificationsLogger = notifications.logger(
      originId = Option(params.getOriginId),
      taskId = Some(compileTaskId),
      moduleId = Some(module.id)
    )
    val selected = BspSelections.mainClass(params)
    val appArgs = selected.map(_.arguments).filter(_.nonEmpty).getOrElse(BspSelections.seq(params.getArguments))
    // `--`: the arguments are for the app, even if one of them is a `--`
    val (task, args) = selected match {
      case Some(main) => (runTasks.runMainTask, Seq(main.className, "--") ++ appArgs)
      // it finds the main class itself when `mainClass` is not set
      case None => (runTasks.runTask, Seq("--") ++ appArgs)
    }
    val runCmd =
      try executeTask(serverNotificationsLogger, module.id, task, args, params.getOriginId)
      catch {
        case e: TaskEvaluationException =>
          if !app.cancelled then client.onBuildShowMessage(ShowMessageParams(MessageType.ERROR, e.getMessage))
          Seq.empty
      }
    if runCmd.isEmpty then {
      logger.error(s"Failed to run module ${module.id} via BSP")
      if app.cancelled then StatusCode.CANCELLED else StatusCode.ERROR
    } else {
      val wd = Option(params.getWorkingDirectory)
        .map(uri => os.Path(java.nio.file.Path.of(new java.net.URI(uri))))
        .getOrElse(os.pwd)
      val env = moduleForkEnv(module) ++
        Option(params.getEnvironmentVariables).map(_.asScala.toMap).getOrElse(Map.empty) ++
        selected.map(_.env).getOrElse(Map.empty)
      val cmd = runCmd.take(1) ++ selected.map(_.jvmOptions).getOrElse(Seq.empty) ++ runCmd.drop(1)
      def print(send: PrintParams => Unit) = os.ProcessOutput.Readlines { line =>
        val printParams = PrintParams(params.getOriginId, line + "\n")
        printParams.setTask(taskId)
        send(printParams)
      }
      val process = app.start(
        os.proc(cmd)
          .spawn(
            cwd = wd,
            env = env,
            stdin = "",
            stdout = print(client.onRunPrintStdout),
            stderr = print(client.onRunPrintStderr)
          )
      )
      process.foreach(_.join())
      if app.cancelled then StatusCode.CANCELLED
      else if process.exists(_.exitCode() == 0) then StatusCode.OK
      else StatusCode.ERROR
    }
  }

  override def buildTargetTest(params: TestParams): CompletableFuture[TestResult] =
    cancellableFuture("buildTargetTest", ActiveRequest(params.getOriginId)) { request =>
      logger.debug(s"buildTargetTest for params ${params}")
      ensureRunning()
      val targets = params.getTargets.asScala
      val taskId = TaskId(s"test-${UUID.randomUUID}")
      val taskStartParams = TaskStartParams(taskId)
      taskStartParams.setEventTime(System.currentTimeMillis())
      taskStartParams.setOriginId(params.getOriginId)
      taskStartParams.setMessage(s"Testing modules: ${targets.map(_.moduleId).mkString(", ")}")
      client.onBuildTaskStart(taskStartParams)
      var allTestsSucceeded = true
      withLastGoodState(_ => allTestsSucceeded = false) { projectStateData =>
        val resolvedTargets = resolveVisibleTargets(projectStateData, targets.toSeq)
        val untestableTargets = resolvedTargets.filterNot { case (_, module) =>
          isTestModule(module)
        }
        if untestableTargets.nonEmpty then
          throw DederException(
            s"Targets are not testable: ${untestableTargets.map((targetId, _) => targetId.moduleId).mkString(", ")}"
          )
        val selection = BspSelections.tests(params)
        val frameworkArgs = BspSelections.seq(params.getArguments) match {
          case Seq() => Seq.empty
          case args  => Seq("--") ++ args
        }
        for
          (targetId, module) <- resolvedTargets
          selectors <- selection.selectorsFor(targetId)
          if !request.cancelled
        do {
          val moduleId = module.id
          try {
            val module = projectStateData.tasksResolver.modulesMap(moduleId)
            val testTask = module.`type` match {
              case ModuleType.SCALA_JS_TEST     => scalaJsTasks.testJsTask
              case ModuleType.SCALA_NATIVE_TEST => scalaNativeTasks.testNativeTask
              case _                            => coreTasks.testTask
            }
            val subtaskId = TaskId(s"test-${moduleId}-${UUID.randomUUID}")
            subtaskId.setParents(List(taskId.getId).asJava)
            val serverNotificationsLogger =
              notifications.logger(
                originId = Option(params.getOriginId),
                taskId = Some(subtaskId),
                moduleId = Some(moduleId)
              )
            val testRes = executeTask(
              serverNotificationsLogger,
              moduleId,
              testTask,
              args = selectors ++ frameworkArgs,
              originId = params.getOriginId
            )
            if !testRes.success then allTestsSucceeded = false
          } catch case e: TaskEvaluationException => allTestsSucceeded = false
        }
      }
      val status =
        if request.cancelled then StatusCode.CANCELLED
        else if allTestsSucceeded then StatusCode.OK
        else StatusCode.ERROR
      val taskFinishParams = TaskFinishParams(taskId, status)
      taskFinishParams.setEventTime(System.currentTimeMillis())
      taskFinishParams.setOriginId(params.getOriginId)
      taskFinishParams.setMessage(s"Finished testing modules: ${targets.map(_.moduleId).mkString(", ")}")
      client.onBuildTaskFinish(taskFinishParams)
      val result = TestResult(status)
      result.setOriginId(params.getOriginId)
      logger.debug(s"buildTargetTest for params ${params} return: ${result}")
      result
    }

  override def debugSessionStart(params: DebugSessionParams): CompletableFuture[DebugSessionAddress] =
    javaFuture("debugSessionStart") {
      logger.debug(s"debugSessionStart for params ${params}")
      ensureRunning()
      throw new NotImplementedError("debugSessionStart is not supported in Deder BSP server")
    }

  override def onRunReadStdin(params: ReadParams): Unit = {
    logger.debug(s"onRunReadStdin for params ${params}")
    ensureRunning()
    throw new NotImplementedError("onRunReadStdin is not supported in Deder BSP server")
  }

  override def buildShutdown(): CompletableFuture[Object] = javaFuture("buildShutdown") {
    logger.debug(s"buildShutdown")
    ensureRunning()
    running.set(false)
    null.asInstanceOf[Object]
  }

  override def onBuildExit(): Unit = ProjectContext.run(projectContext) {
    traced("onBuildExit") {
      logger.debug(s"onBuildExit")
      stopRunningApps()
      onExit() // just closes the unix socket connection
    }
  }

  override def publishBuildProblems(problems: Seq[BuildProblem]): Unit =
    diagnostics.publishBuildProblems(problems)

  override def showPluginWarnings(warnings: Seq[String]): Unit =
    warnings.foreach { warning =>
      try client.onBuildShowMessage(new ShowMessageParams(MessageType.WARNING, warning))
      catch { case NonFatal(e) => logger.warn(s"Failed to send plugin warning to BSP client: ${e.getMessage}") }
    }

  override def notifyBuildTargetsChanged(oldModules: Seq[DederModule], newModules: Seq[DederModule]): Unit = {
    val rootUri = DederGlobals.projectRootDir.toURI.toString
    val events = BspTargetChanges.events(oldModules, newModules, rootUri)
    if events.nonEmpty then
      try client.onBuildTargetDidChange(new DidChangeBuildTarget(events.asJava))
      catch { case NonFatal(e) => logger.warn(s"Failed to notify BSP client about config change: ${e.getMessage}") }
  }

  override def initiateShutdown(): Unit = {
    logger.info("Initiating BSP server shutdown (CLI shutdown requested)...")
    running.set(false)
    cancelInFlightCompilationsOnShutdown()
    Thread
      .ofVirtual()
      .name("bsp-shutdown-close")
      .start(() => {
        try Thread.sleep(200) // give JSON-RPC layer a brief window to flush cancelled responses
        catch {
          case _: InterruptedException =>
        }
        try { onExit() }
        catch { case NonFatal(_) => }
      })
  }

  private[deder] override def cleanupCompletedInFlight(): Int = {
    val stale = inFlightCompilations.values().asScala.toSet.filter(_.compileFuture.isDone)
    stale.foreach { s =>
      s.modulesBeingCompiled.foreach { modId =>
        inFlightCompilations.remove(modId, s)
      }
    }
    stale.size
  }

  /** Apps started by the client don't outlive its session. */
  def stopRunningApps(): Unit =
    activeRequests.asScala.collect { case app: RunningApp => app }.foreach(_.cancel())

  private def cancelInFlightCompilationsOnShutdown(): Unit = {
    activeRequests.forEach(_.cancel())
    val inFlightSnapshot = inFlightCompilations.values().asScala.toSet
    inFlightSnapshot.foreach { inFlight =>
      Option(inFlight.primaryOriginId).filter(_.nonEmpty).foreach(projectState.cancelRequest)
      inFlight.pendingRequests.asScala.foreach { pr =>
        Option(pr.originId).filter(_.nonEmpty).foreach(projectState.cancelRequest)
      }
      if !inFlight.compileFuture.isDone then
        inFlight.compileFuture.complete(cancelledCompileResult(inFlight.primaryOriginId))
    }
  }

  private def cancelledCompileResult(originId: String): CompileResult = {
    val cancelled = new CompileResult(StatusCode.CANCELLED)
    cancelled.setOriginId(originId)
    cancelled
  }

  private def ensureRunning(): Unit = {
    if !running.get then throw DederException("BSP server is shut down, not accepting more requests")
  }

  private def visibleModuleIds(projectStateData: DederProjectStateData): Set[String] =
    BspVisibleTargets.visibleModuleIds(projectStateData.projectConfig.modules.asScala.toSeq)

  private def resolveVisibleTarget(
      projectStateData: DederProjectStateData,
      targetId: BuildTargetIdentifier
  ): DederModule =
    resolveVisibleTargets(projectStateData, Seq(targetId)).head._2

  private def resolveVisibleTargets(
      projectStateData: DederProjectStateData,
      targetIds: Seq[BuildTargetIdentifier]
  ): Seq[(BuildTargetIdentifier, DederModule)] = {
    val visibleIds = visibleModuleIds(projectStateData)
    targetIds.map { targetId =>
      val moduleId = targetId.moduleId
      projectStateData.tasksResolver.modulesMap.get(moduleId) match {
        case Some(module) if visibleIds.contains(moduleId) =>
          targetId -> module
        case Some(_) =>
          throw DederException(s"BSP target '$moduleId' is not visible")
        case None =>
          throw DederException(s"Unknown BSP target '$moduleId'")
      }
    }
  }

  private def targetIdOf(moduleId: String): Option[BuildTargetIdentifier] =
    withLastGoodState(_ => None) { projectStateData =>
      projectStateData.tasksResolver.modulesMap.get(moduleId).map(buildTargetId)
    }

  private def withLastGoodState[T](onError: String => T)(f: DederProjectStateData => T): T =
    withLastGoodState(Some(onError))(f)

  private def withLastGoodState[T](onError: Option[String => T])(f: DederProjectStateData => T): T =
    projectState.readState(useLastGood = true) match {
      case Left(errorMessage) =>
        onError
          .map(_.apply(errorMessage))
          .getOrElse(throw DederException(s"Cannot get last good project state: ${errorMessage}"))
      case Right(projectStateData) =>
        f(projectStateData)
    }

  private def tryExecuteTask[T](
      serverNotificationsLogger: ServerNotificationsLogger,
      moduleId: String,
      task: Task[T, ?, ?],
      args: Seq[String] = Seq.empty
  )(fallback: => T): T =
    try executeTask(serverNotificationsLogger, moduleId, task, args)
    catch case _: TaskEvaluationException => fallback

  private def executeTask[T](
      serverNotificationsLogger: ServerNotificationsLogger,
      moduleId: String,
      task: Task[T, ?, ?],
      args: Seq[String] = Seq.empty,
      originId: String = null
  ): T =
    projectState
      .executeTask(
        moduleId,
        task,
        args,
        serverNotificationsLogger,
        useLastGood = true,
        requestId = Option(originId),
        callerType = CallerType.Bsp
      )
      .res

  /** Execute the compile task, exposing whether the result was served from cache (in which case the compiler was
    * skipped and no live diagnostics notifications were emitted).
    */
  private def executeCompileTask(
      serverNotificationsLogger: ServerNotificationsLogger,
      moduleId: String,
      originId: String
  ): (res: ba.sake.deder.core.CompileResult, fromCache: Boolean) = {
    val r = projectState.executeTask(
      moduleId,
      coreTasks.compileTask,
      Seq.empty,
      serverNotificationsLogger,
      useLastGood = true,
      requestId = Option(originId),
      callerType = CallerType.Bsp
    )
    (r.res, r.fromCache)
  }

  /** Silent background compilation of all visible modules on BSP init. Suppresses task progress notifications (no
    * onBuildTaskStart/Progress/Finish) — only diagnostics are published. Called asynchronously from
    * [[onBuildInitialized]] so the IDE sees errors immediately.
    */
  private def compileAllModulesOnInit(): Unit = {
    projectState.readState(useLastGood = true) match {
      case Left(errorMessage) =>
        logger.info(s"Skipping silent compile-on-init: project state unavailable ($errorMessage)")
      case Right(projectStateData) =>
        val visibleIds = BspVisibleTargets.visibleModuleIds(projectStateData.projectConfig.modules.asScala.toSeq)
        visibleIds.foreach { moduleId =>
          try {
            val silentLogger = notifications.logger(moduleId = Some(moduleId))
            val (compileResult, _) = executeCompileTask(silentLogger, moduleId, originId = null)
            targetIdOf(moduleId).foreach { targetId =>
              diagnostics.publishCompileResult(moduleId, compileResult, targetId)
            }
          } catch {
            case _: TaskEvaluationException =>
              logger.debug(s"Silent compile-on-init failed for module $moduleId (module may have compile errors)")
            case NonFatal(e) =>
              logger.warn(s"Silent compile-on-init failed for module $moduleId: ${e.getMessage}")
          }
        }
    }
  }

  private def cancellableFuture[T, R <: ActiveRequest](spanName: String, request: R)(
      thunk: R => T
  ): CompletableFuture[T] = {
    // registered right away: the request can be cancelled before a worker thread picks it up
    activeRequests.add(request)
    val future = javaFuture(spanName, Option(request.originId))(thunk(request))
    future.whenComplete((_, _) => { activeRequests.remove(request); () })
    future
  }

  private def javaFuture[T](spanName: String, originId: Option[String] = None)(thunk: => T): CompletableFuture[T] = {
    // Capture W3C traceparent on the dispatch thread (ThreadLocal is lost across supplyAsync)
    val capturedTraceparent = Option(RequestContext.traceparent.get())
    runningRequests.incrementAndGet()
    CompletableFuture.supplyAsync { () =>
      try
        ProjectContext.run(projectContext) {
          // Propagate to the async worker thread so traced() can read it
          capturedTraceparent.foreach(RequestContext.traceparent.set)
          traced(spanName, originId) {
            thunk
          }
        }
      finally {
        lastRequestFinishedAt = System.nanoTime()
        runningRequests.decrementAndGet()
      }
    }
  }

  private def traced[T](spanName: String, originId: Option[String] = None)(thunk: => T): T = {
    val spanBuilder = OTEL.TRACER
      .spanBuilder(s"bsp.${spanName}")
      .setAttribute("originId", originId.getOrElse("unknown"))
      .setAttribute("clientId", clientParams.map(_.getDisplayName).getOrElse("unknown"))
      .setAttribute("clientVersion", clientParams.map(_.getVersion).getOrElse("unknown"))
      .setAttribute("clientBspVersion", clientParams.map(_.getBspVersion).getOrElse("unknown"))
      .setAttribute("request.id", UUID.randomUUID().toString)

    // Link to Metals' parent span if traceparent is present
    Option(RequestContext.traceparent.get()).foreach { tp =>
      spanBuilder.setParent(OTEL.extractParentContext(tp))
    }

    val span = spanBuilder.startSpan()
    try {
      Using.resource(span.makeCurrent()) { scope =>
        thunk
      }
    } catch {
      case e: Throwable =>
        span.recordException(e)
        span.setStatus(OtelStatusCode.ERROR)
        logger.error(s"Unhandled exception in BSP handler '$spanName'", e)
        throw e
    } finally {
      RequestContext.traceparent.remove()
      span.end()
    }
  }
}
