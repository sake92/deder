package ba.sake.deder.project

import java.time.{Duration, Instant}
import java.time.format.{DateTimeFormatter, FormatStyle}
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.TimeUnit
import scala.collection.mutable.ArrayBuffer
import scala.util.control.NonFatal
import scala.util.Using
import com.typesafe.scalalogging.StrictLogging
import io.opentelemetry.api.trace.StatusCode
import scala.jdk.CollectionConverters.*
import ba.sake.deder.WildcardUtils
import ba.sake.deder.coretasks.*
import ba.sake.deder.tasks.*
import ba.sake.deder.core.*
import ba.sake.deder.config.{ConfigParser, DederProject}
import ba.sake.deder.deps.DependencyResolver
import ba.sake.deder.pluginhost.{
  CoreTasksBridge,
  LoadedPlugin,
  PluginCompiler,
  PluginHostServices,
  PluginLoader,
  RetiredPlugins,
  ScalaJsTasksBridge,
  ScalaNativeTasksBridge
}
import ba.sake.deder.toPrettyString
import ba.sake.deder.scalajs.ScalaJsTasks
import ba.sake.deder.scalanative.ScalaNativeTasks
import ba.sake.deder.publish.PublishTasks
import ox.*

object DederProjectState {

  /** How long to wait after a failed parse before checking whether the config was still being written. */
  private val ConfigSettleMillis = 100L
}

class DederProjectState(
    coreTasks: CoreTasks,
    publishTasks: PublishTasks,
    scalaJsTasks: ScalaJsTasks,
    scalaNativeTasks: ScalaNativeTasks,
    tasksRegistry: TasksRegistry,
    maxInactiveSeconds: Int,
    taskLockTimeoutSeconds: Int,
    cancelGracePeriodMs: Long,
    onShutdown: () => Unit,
    configFile: os.Path,
    val internals: DederProjectInternalsImpl
) extends StrictLogging {

  private val maxInactiveDuration = Duration.ofSeconds(maxInactiveSeconds)
  private val taskLockTimeoutEnabled = taskLockTimeoutSeconds > 0

  @volatile private var shutdownStarted = false

  private val configParser = ConfigParser(writeJson = true)
  private val baseTasks = tasksRegistry.all

  // Not a monitor: on JDK 21 a virtual thread blocked on `synchronized` keeps its carrier thread, so enough waiting
  // requests would leave none for the one that holds the lock.
  private val stateLock = new ReentrantLock()
  private var current: Either[String, DederProjectStateData] = Left("Project state is uninitialized")
  // used for BSP
  private var lastGood: Either[String, DederProjectStateData] = Left("Project state is uninitialized")

  private val lastRequestEndedAt = new java.util.concurrent.atomic.AtomicReference[Instant](Instant.now())
  private val inFlightRequests = new AtomicInteger(0)

  private val watchedTasks = WatchedTasks(
    new WatchedTasks.Runner {
      def check[T](watchedTask: WatchedTaskData, moduleId: String, task: Task[T, ?, ?]) =
        executeTask(
          moduleId,
          task,
          watchedTask.args,
          ServerNotificationsLogger(_ => ()),
          watch = true,
          useLastGood = watchedTask.useLastGood
        )

      def rerun(watchedTask: WatchedTaskData): Unit =
        executeCLI(
          Seq(watchedTask.taskInstance.moduleId),
          watchedTask.taskInstance.task.name,
          watchedTask.args,
          watchedTask.serverNotificationsLogger,
          watchedTask.useLastGood,
          startWatch = false,
          exitOnEnd = false,
          watch = true
        )
    }
  )

  private var loadedPlugins = Seq.empty[LoadedPlugin]
  // plugins replaced by a reload, closed once no request that may still use them is running
  private val retiredPlugins = RetiredPlugins(() => inFlightRequests.get())
  // shared across reloads, so in-flight requests and requests on the reloaded state use the same task locks
  private val taskLocks = TaskLockRegistry()
  private val outputCleaner = OutputCleaner(taskLockTimeoutSeconds)
  private val cliResultsReporter = CliResultsReporter(internals)
  @volatile private var pluginsLoadedNanos = System.nanoTime()
  // deder.pkl plus local .pkl files it amends/imports (transitively); a change to any of them reloads the project
  @volatile private var _configFiles: Set[os.Path] = Set(configFile)
  // the state of the config files when they were last loaded; guarded by stateLock
  private var loadedConfigStamps = Map.empty[os.Path, ConfigFileStamp]

  // Must be declared before the `reloadProject()` call below (constructor initialization order).
  val bspConnections = BspConnections()

  // dependencies that don't resolve and config errors, shown to BSP clients as diagnostics in deder.pkl
  // Must be declared before the `reloadProject()` call below (constructor initialization order).
  val buildProblems = new BuildProblems(
    () => Seq(configFile) ++ (_configFiles - configFile).toSeq.sortBy(_.toString),
    bspConnections.publishBuildProblems
  )

  reloadProject()

  /** Start server-owned background workers in the startup project scope. */
  def startBackgroundWorkers()(using Ox): Unit =
    forkUserDiscard { runInactiveShutdownChecker() }
    forkUserDiscard { runProjectRootChecker() }

  def readState(useLastGood: Boolean): Either[String, DederProjectStateData] =
    withStateLock {
      if useLastGood then
        lastGood match {
          case Left(_)      => current // current has latest error message!
          case Right(value) => Right(value)
        }
      else current
    }

  private def readCurrentOrLastGood: Either[String, DederProjectStateData] =
    withStateLock { current.orElse(lastGood) }

  /** Tells the user when an operation falls back to the last valid config because the current one has errors. */
  def warnIfUsingLastGood(onOutput: String => Unit): Unit =
    withStateLock(current.left.toOption).foreach { err =>
      onOutput(s"⚠️  deder.pkl has errors, using the last valid configuration:\n$err")
    }

  /** Returns watch-ignore patterns from the Pkl project config. Uses lastGood state as a fallback (consistent with BSP
    * behavior). Returns an empty Seq if no valid project config is loaded.
    */
  def getWatchIgnorePatterns(): Seq[String] =
    readCurrentOrLastGood match {
      case Right(data) =>
        val watchIgnore = data.projectConfig.watchIgnore
        if watchIgnore != null then watchIgnore.asScala.toSeq
        else Seq.empty
      case Left(_) => Seq.empty
    }

  def configFiles: Set[os.Path] = _configFiles

  /** Reloads the project if a config file changed since it was last loaded. Commands call it first, because the file
    * watcher can take a while to notice an edit. It costs only a few file stats when nothing changed.
    */
  def reloadProjectIfChanged(): Unit = {
    val reloaded = withStateLock {
      Option.when(ConfigFileStamp.of(_configFiles) != loadedConfigStamps)(reloadProjectLocked())
    }
    reloaded.foreach(afterReload)
  }

  def reloadProject(): Unit = {
    afterReload(reloadProjectLocked())
  }

  /** Must be called without holding the stateLock: it runs tasks, which need the state too.
    *
    * @param previousModules
    *   modules before the reload, None if the new config has errors
    */
  private def afterReload(previousModules: Option[Seq[DederProject.DederModule]]): Unit = {
    try
      previousModules match {
        case Some(modules) =>
          watchedTasks.configLoaded(Option.when(pluginLoadWarnings.nonEmpty)(pluginsNotLoadedMessage))
          notifyBspClientsOfConfigChange(modules)
          bspConnections.showPluginWarnings(pluginLoadWarnings)
        case None =>
          withStateLock(current.left.toOption).foreach { error =>
            watchedTasks.configFailed(projectNotAvailableMessage(error))
          }
      }
    catch {
      case NonFatal(e) => logger.warn(s"Error after project load: ${e.getMessage}", e)
    }
    retiredPlugins.closeIfIdle()
    buildProblems.configLoaded(withStateLock(current.left.toOption))
  }

  private def withStateLock[T](f: => T): T = {
    stateLock.lock()
    try f
    finally stateLock.unlock()
  }

  /** Editors can truncate a file before writing it, so a config read in between is empty or cut off. When parsing fails
    * and the files changed meanwhile, parses them again instead of reporting an error that isn't there.
    */
  private def parseConfig(retriesLeft: Int = 3): (Either[String, DederProject], Set[os.Path]) = {
    val stampsBefore = ConfigFileStamp.of(_configFiles)
    val (config, files) = configParser.parseTrackingFiles(configFile)
    if config.isLeft && retriesLeft > 0 && {
        Thread.sleep(DederProjectState.ConfigSettleMillis)
        ConfigFileStamp.of(_configFiles) != stampsBefore
      }
    then parseConfig(retriesLeft - 1)
    else {
      // stamps from before parsing: a change during parsing must count as a change
      loadedConfigStamps = ConfigFileStamp.of(files ++ _configFiles) ++ stampsBefore
      (config, files)
    }
  }

  /** Returns the modules before the reload, or None if the new config has errors. */
  private def reloadProjectLocked(): Option[Seq[DederProject.DederModule]] = withStateLock(loadProject())

  private def loadProject(): Option[Seq[DederProject.DederModule]] = {
    if !os.exists(configFile) || !os.isFile(configFile) then {
      val errorMessage =
        s"No deder.pkl found at '${configFile}'. Create a deder.pkl configuration file in your project root to get started."
      logger.warn(errorMessage)
      loadedConfigStamps = ConfigFileStamp.of(_configFiles)
      current = Left(errorMessage)
      None
    } else
      try {
        val (newProjectConfig, loadedConfigFiles) = parseConfig()
        // on failure keep the old files too: the broken import may not have been reached this time
        _configFiles = if newProjectConfig.isRight then loadedConfigFiles else _configFiles ++ loadedConfigFiles
        loadedConfigStamps = loadedConfigStamps.filter((file, _) => _configFiles.contains(file))
        newProjectConfig match {
          case Left(errorMessage) =>
            logger.warn(s"Failed to load project config: $errorMessage")
            current = Left(errorMessage)
            None
          case Right(newConfig) =>
            val userRepoUrls = newConfig.repositories.asScala.map(_.url).toSeq
            val assembledRepos =
              try DependencyResolver.assembleRepositories(userRepoUrls, newConfig.includeDefaultRepos)
              catch
                case e: IllegalArgumentException =>
                  logger.warn(s"Invalid repository configuration: ${e.getMessage}")
                  current = Left(e.getMessage)
                  return None
            val dependencyResolver = new DependencyResolver(assembledRepos, internals.registry)

            // Load plugin tasks before TasksResolver so they are included in the execution graph.
            // Plugin tasks are kept separately and the effective registry is rebuilt per reload.
            val pluginServices = PluginHostServices(
              coreTasks = CoreTasksBridge(coreTasks, publishTasks),
              scalaJsTasks = ScalaJsTasksBridge(scalaJsTasks),
              scalaNativeTasks = ScalaNativeTasksBridge(scalaNativeTasks),
              compiler = PluginCompiler(coreTasks.zincCompilersCache)
            )
            // Build a single mutable registry, starting from base tasks.
            // The adapter wraps this same registry — plugins query it during init(),
            // and after load we add plugin tasks to it so TasksResolver sees them too.
            val effectiveRegistry = TasksRegistry(baseTasks)
            val tasksRegistryApi = TasksRegistryApiAdapter(effectiveRegistry)
            val pluginLoader =
              PluginLoader(pluginServices, dependencyResolver, tasksRegistryApi)
            val loadResult = pluginLoader.load(loadedPlugins, configFile, newConfig)
            retiredPlugins.retire(loadedPlugins)
            loadedPlugins = loadResult.loadedPlugins

            // Build info for ALL configured plugins, including failed ones with errors.
            val configuredIds = newConfig.plugins.asScala.map(_.id).toSeq
            val loadedMap = loadedPlugins
              .map(lp =>
                lp.plugin.id ->
                  LoadedPluginInfo(lp.plugin.id, lp.tasks.map(_.name))
              )
              .toMap
            val errorMap = loadResult.errors.map(e => e.pluginId -> e.error).toMap
            val allPluginInfo = configuredIds.map { id =>
              loadedMap.getOrElse(id, LoadedPluginInfo(id, Seq.empty, Some(errorMap.getOrElse(id, "Not loaded"))))
            }
            internals.setLoadedPlugins(allPluginInfo)
            pluginsLoadedNanos = System.nanoTime()

            // Add plugin tasks to the same registry the adapter points to
            for task <- loadedPlugins.flatMap(_.tasks) do effectiveRegistry.add(task.asInstanceOf[Task[?, ?, ?]])

            val tasksResolver = TasksResolver(newConfig, effectiveRegistry, taskLocks)
            val executionPlanner =
              ExecutionPlanner(tasksResolver.taskInstancesGraph, tasksResolver.taskInstancesPerModule)

            // Capture old modules BEFORE overwriting state (for config-change diff)
            val previousModules =
              readState(useLastGood = true).map(_.projectConfig.modules.asScala.toSeq).getOrElse(Seq.empty)

            val goodProjectStateData =
              DederProjectStateData(newConfig, effectiveRegistry, tasksResolver, executionPlanner, dependencyResolver)
            lastGood = Right(goodProjectStateData)
            current = Right(goodProjectStateData)
            // Update global semaphores from project config
            val cpus = Runtime.getRuntime.availableProcessors()
            val activeCompilers = if newConfig.maxActiveCompilers <= 0 then cpus else newConfig.maxActiveCompilers.toInt
            val concurrentForks =
              if newConfig.maxConcurrentTestForks <= 0 then cpus else newConfig.maxConcurrentTestForks.toInt
            DederGlobals.setCompileSemaphore(activeCompilers)
            DederGlobals.setTestForkSemaphore(concurrentForks)
            Some(previousModules)
        }
      } catch {
        case NonFatal(e) =>
          val errorMessage = s"Error during project load: ${e.getMessage}"
          logger.warn(errorMessage)
          current = Left(errorMessage)
          None
      }
  }

  // requests waiting for task locks, so that a cancel can wake them up
  private val lockWaiters = java.util.concurrent.ConcurrentHashMap[String, Thread]()

  // CLI requests whose output buffer executeCLI finishes (after the summary), not executeTasks
  private val cliOwnedRequests = java.util.concurrent.ConcurrentHashMap.newKeySet[String]()

  def executeCLI(
      moduleSelectors: Seq[String],
      taskName: String,
      args: Seq[String],
      serverNotificationsLogger: ServerNotificationsLogger,
      useLastGood: Boolean = false,
      startWatch: Boolean = false,
      exitOnEnd: Boolean = true,
      watch: Boolean = false
  ): Unit = {
    val requestId = RequestContext.current.get().requestId
    cliOwnedRequests.add(requestId)
    try
      executeCLIImpl(
        moduleSelectors,
        taskName,
        args,
        internals.outputs.capture(requestId, serverNotificationsLogger),
        useLastGood,
        startWatch,
        exitOnEnd,
        watch
      )
    finally {
      cliOwnedRequests.remove(requestId)
      internals.outputs.finish(requestId)
    }
  }

  /** A singleton task, like `run`, can execute only on one module. If none are selected, test modules don't count. */
  private def forSingleton(
      values: Seq[(String, TaskInstance)],
      taskName: String,
      modulesSelected: Boolean
  ): Seq[(String, TaskInstance)] =
    if values.size <= 1 || !values.exists(_._2.task.singleton) then values
    else {
      val candidates = if modulesSelected then values else values.filterNot(_._2.module.`type`.name.endsWith("_TEST"))
      if candidates.size == 1 then candidates
      else {
        val moduleId = candidates.headOption.getOrElse(values.head)._1
        throw InvalidSelectionException(
          s"Task '$taskName' can run on only one module at a time, choose it with -m, e.g. deder exec -t $taskName -m $moduleId"
        )
      }
    }

  private def executeCLIImpl(
      moduleSelectors: Seq[String],
      taskName: String,
      args: Seq[String],
      serverNotificationsLogger: ServerNotificationsLogger,
      useLastGood: Boolean,
      startWatch: Boolean,
      exitOnEnd: Boolean,
      watch: Boolean
  ): Unit = try {
    val ctx = RequestContext.current.get()
    // a rerun in watch mode must not reload: a reload triggers reruns
    if startWatch || !watch then retryFailedPlugins()
    val state = readState(useLastGood) match
      case Left(err) => throw TaskEvaluationException(projectNotAvailableMessage(err))
      case Right(s)  => s

    // before looking up the task: it can be a task of the plugin
    failIfPluginsNotLoaded()

    val allModuleIds = state.tasksResolver.allModules.map(_.id)
    val selectedModuleIds =
      if moduleSelectors.isEmpty then Right(allModuleIds)
      else WildcardUtils.getMatchesOrRecommendations(allModuleIds, moduleSelectors)

    selectedModuleIds match {
      case Left(recommendedModuleIds) =>
        val msg =
          if recommendedModuleIds.isEmpty then s"No modules found for selectors: ${moduleSelectors.mkString(", ")}"
          else s"No modules found, did you mean: ${recommendedModuleIds.mkString(", ")} ?"
        throw InvalidSelectionException(msg)
      case Right(moduleIds) =>
        val relevantModuleAndTasks = state.executionPlanner.getTaskInstances(moduleIds, taskName) match {
          case Left(recommendations) =>
            val msg =
              if recommendations.isEmpty then s"No '${taskName}' tasks found"
              else s"No '${taskName}' tasks found, did you mean: ${recommendations.mkString(", ")} ?"
            throw InvalidSelectionException(msg)
          case Right(allValues) =>
            val values = forSingleton(allValues, taskName, modulesSelected = moduleSelectors.nonEmpty)
            val plural = if values.size > 1 then "s" else ""
            val modulesString =
              values.take(5).map(_._1).mkString(", ") + (if values.size > 5 then s", and ${values.size - 5} more"
                                                         else "")
            serverNotificationsLogger.add(
              ServerNotification.logInfo(
                s"Executing '${taskName}' task on module${plural}: ${modulesString}"
              )
            )
            values
        }
        val relevantModuleIds = relevantModuleAndTasks.map(_._1)
        // before the first run, so that a change during it causes a rerun
        if startWatch then {
          relevantModuleAndTasks.foreach { case (moduleId, taskInstance) =>
            val affectingSourceFileTasks = state.executionPlanner.getAffectingSourceFileTasks(moduleId, taskName)
            val affectingConfigValueTasks = state.executionPlanner.getAffectingConfigValueTasks(moduleId, taskName)
            val watchedTask = WatchedTaskData(
              ctx,
              taskInstance,
              args,
              serverNotificationsLogger,
              useLastGood,
              affectingSourceFileTasks,
              affectingConfigValueTasks
            )
            watchedTasks.add(watchedTask)
          }
        }
        val execStartNanos = System.nanoTime()
        val results = executeTasks(
          ctx.requestId,
          CallerType.Cli,
          relevantModuleIds,
          taskName,
          args,
          watch = watch,
          serverNotificationsLogger,
          useLastGood = useLastGood
        )
        val totalDuration = Duration.ofNanos(System.nanoTime() - execStartNanos)
        val summarySuccessful = cliResultsReporter.report(results, ctx, totalDuration, serverNotificationsLogger)
        if startWatch then {
          relevantModuleAndTasks.foreach { case (moduleId, taskInstance) =>
            serverNotificationsLogger.add(
              ServerNotification.logInfo(s"⌚ Executing ${moduleId}.${taskName} in watch mode...", moduleId)
            )
          }
        }
        if exitOnEnd then {
          val allSuccessful = results.forall {
            case TaskExecResult.Success(ti, value, _, _) => ti.task.isResultSuccessfulUnsafe(value)
            case _                                       => false // Failure and Skipped are always unsuccessful
          } && summarySuccessful
          val ts = DateTimeFormatter
            .ofLocalizedDateTime(FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault())
            .format(Instant.now())
          val statusStr = if allSuccessful then "Finished" else "Failed"
          // the client would show it after the process it runs (e.g. an app), whose end we don't know
          if !(allSuccessful && internals.outputs.isProcessRequested(ctx.requestId)) then
            serverNotificationsLogger.add(
              ServerNotification.logInfo(s"$statusStr in ${totalDuration.toPrettyString} at $ts")
            )
          serverNotificationsLogger.add(ServerNotification.RequestFinished(success = allSuccessful))
        }
    }
  } catch {
    case e: InvalidSelectionException =>
      // nothing was executed, so there is no request to record; also ends a --watch request
      serverNotificationsLogger.add(ServerNotification.logError(e.getMessage, source = Some("server-cli")))
      serverNotificationsLogger.add(ServerNotification.RequestFinished(success = false))
    case e: PluginsNotLoadedException =>
      serverNotificationsLogger.add(ServerNotification.logError(e.getMessage, source = Some("server-cli")))
      // a running watch goes on: it reruns when the plugins load again
      if startWatch || !watch then serverNotificationsLogger.add(ServerNotification.RequestFinished(success = false))
    case NonFatal(e) =>
      serverNotificationsLogger.add(ServerNotification.logError(e.getMessage, source = Some("server-cli")))
      // a watch that could not start would never run anything, e.g. with errors in deder.pkl
      if startWatch || !watch then serverNotificationsLogger.add(ServerNotification.RequestFinished(success = false))
  }

  def executeTask[T](
      moduleId: String,
      task: Task[T, ?, ?],
      args: Seq[String],
      serverNotificationsLogger: ServerNotificationsLogger,
      watch: Boolean = false,
      useLastGood: Boolean = false,
      requestId: Option[String] = None,
      callerType: CallerType = CallerType.Cli
  ): (res: T, changed: Boolean, fromCache: Boolean) = {
    val span = OTEL.TRACER
      .spanBuilder(s"${moduleId}.${task.name}")
      .setAttribute("moduleId", moduleId)
      .setAttribute("taskName", task.name)
      .startSpan()
    try {
      Using.resource(span.makeCurrent()) { scope =>
        val reqId = requestId.getOrElse(UUID.randomUUID().toString)
        val resOpt =
          executeTasks(
            reqId,
            callerType,
            Seq(moduleId),
            task.name,
            args,
            watch,
            serverNotificationsLogger,
            useLastGood
          )

        val res = resOpt match {
          case Seq(singleResult) => singleResult
          case Seq() =>
            throw TaskEvaluationException(s"Task '${task.name}' on module '${moduleId}' did not produce a result")
          case _ =>
            throw TaskEvaluationException(s"Multiple results returned for task '${task.name}' on module '${moduleId}'")
        }

        res match
          case TaskExecResult.Success(_, value, changed, fromCache) => (value.asInstanceOf[T], changed, fromCache)
          case TaskExecResult.Failure(ti, error, _, _, _) =>
            throw TaskEvaluationException(s"${ti.id}: $error")
          case TaskExecResult.Skipped(ti, because) =>
            throw TaskEvaluationException(s"${ti.id} ${TaskExecResult.skipReason(because)}")
          case TaskExecResult.Cancelled(ti, message) =>
            throw TaskEvaluationException(s"${ti.id}: $message")
      }
    } catch {
      case e: Throwable =>
        span.recordException(e)
        span.setStatus(StatusCode.ERROR)
        throw e
    } finally span.end()
  }

  /** Executes a single task on many modules.
    *
    * @param requirePlugins
    *   fail if a configured plugin isn't loaded. The IDE and internal lookups work without it.
    */
  def executeTasks(
      requestId: String,
      callerType: CallerType,
      moduleIds: Seq[String], // nonempty please :')
      taskName: String,
      args: Seq[String],
      watch: Boolean,
      serverNotificationsLogger: ServerNotificationsLogger,
      useLastGood: Boolean,
      requirePlugins: Boolean = false
  ): Seq[TaskExecResult] =
    try
      executeTasksImpl(
        requestId,
        callerType,
        moduleIds,
        taskName,
        args,
        watch,
        internals.outputs.capture(requestId, serverNotificationsLogger),
        useLastGood,
        requirePlugins
      )
    finally if !cliOwnedRequests.contains(requestId) then internals.outputs.finish(requestId)

  private def executeTasksImpl(
      requestId: String,
      callerType: CallerType,
      moduleIds: Seq[String],
      taskName: String,
      args: Seq[String],
      watch: Boolean,
      serverNotificationsLogger: ServerNotificationsLogger,
      useLastGood: Boolean,
      requirePlugins: Boolean
  ): Seq[TaskExecResult] =
    val requestStartNanos = System.nanoTime()
    val requestStartInstant = java.time.Instant.now()
    internals.recordRequestStarted(requestId, callerType, taskName, moduleIds, requestStartInstant)
    // from the start, so that a request can be cancelled while it waits for locks too
    val cancelToken = new AtomicBoolean(false)
    DederGlobals.cancellationTokens.put(requestId, cancelToken)
    def throwIfCancelled(): Unit =
      if cancelToken.get() then throw TaskCancelledException(s"Request for task '${taskName}' was cancelled")
    try {
      inFlightRequests.incrementAndGet()
      if shutdownStarted then throw TaskEvaluationException("Cannot execute tasks - server is shutting down")

      val state = readState(useLastGood) match
        case Left(err) => throw TaskEvaluationException(s"Project state is not available: ${err}")
        case Right(s)  => s
      if requirePlugins then failIfPluginsNotLoaded()

      val plannedTasks = state.executionPlanner.getExecStages(moduleIds, taskName).flatten
      val tasksExecutor =
        TasksExecutor(
          state.projectConfig,
          state.tasksResolver.modulesGraph,
          state.tasksResolver.taskInstancesGraph,
          state.dependencyResolver,
          internals,
          (ti, error) => buildProblems.taskFinished(ti.moduleId, ti.task.name, error)
        )
      val allTaskInstances = plannedTasks.sortBy(_.id) // essential!!
      internals.transitionToAcquiringLocks(requestId, allTaskInstances.size)
      val acquiredLocks = ArrayBuffer.empty[TaskInstance]
      try {
        lockWaiters.put(requestId, Thread.currentThread())
        allTaskInstances.foreach { taskInstance =>
          throwIfCancelled()
          internals.updateLockBlocking(requestId, taskInstance.id)
          // fork a background thread that periodically reports "waiting for lock" to the CLI
          val cancelled = new AtomicBoolean(false)
          val progressThread = Thread
            .ofVirtual()
            .start(() => {
              try {
                Thread.sleep(10_000) // first message after 10 seconds
                while (!cancelled.get()) {
                  serverNotificationsLogger.add(
                    ServerNotification.logInfo(s"Waiting for lock on ${taskInstance.id}...")
                  )
                  Thread.sleep(10_000)
                }
              } catch {
                case _: InterruptedException => // stopped
              }
            })
          try
            if taskLockTimeoutEnabled then
              val acquired = taskInstance.lock.tryLock(taskLockTimeoutSeconds.toLong, TimeUnit.SECONDS)
              if !acquired then
                throw TaskLockTimeoutException(
                  s"Timed out waiting for lock on task '${taskInstance.id}' after ${taskLockTimeoutSeconds}s. " +
                    s"The lock is held by another in-flight request. Consider increasing 'taskLockTimeoutSeconds' in .deder/server.properties."
                )
            else taskInstance.lock.lockInterruptibly()
          finally
            cancelled.set(true)
            progressThread.interrupt()
          acquiredLocks += taskInstance
          internals.updateLockAcquired(requestId, taskInstance.id)
        }
        stopWaitingForLocks(requestId, cancelToken)
        throwIfCancelled()
        internals.transitionToExecuting(requestId, plannedTasks.map(_.id))
        val TasksExecutor.Results(results, targetDurations) = tasksExecutor.execute(
          requestId,
          plannedTasks,
          moduleIds,
          taskName,
          args,
          watch,
          serverNotificationsLogger
        )
        // replay cached diagnostics to CLI if a replay hook is set (e.g. compile errors)
        if callerType == CallerType.Cli then {
          results.foreach {
            case TaskExecResult.Success(ti, cachedTaskResult, _, /* fromCache = */ true) =>
              ti.task match {
                case ct: CachedTask[?, ?, ?] =>
                  val typedRes = ct.castRes(cachedTaskResult)
                  ct.cliReplayFn.foreach(fn => fn(typedRes, ti.moduleId, serverNotificationsLogger))
                case _ =>
              }
            case _ =>
          }
        }
        val duration = Duration.ofNanos(System.nanoTime() - requestStartNanos)
        val cancelled = Option(DederGlobals.cancellationTokens.get(requestId)).exists(_.get())

        // Collect ALL errors from the result set — Failure, Skipped, and
        // Success-with-unsuccessful-result (e.g., compile with errors):
        val errors = results.flatMap {
          case s: TaskExecResult.Success =>
            if !s.taskInstance.task.isResultSuccessfulUnsafe(s.value) then
              Some(s"${s.taskInstance.id}: ${TaskExecResult.unsuccessfulResultError(s.value)}")
            else None
          case TaskExecResult.Failure(ti, msg, _, _, _) =>
            Some(s"${ti.id}: $msg")
          case TaskExecResult.Skipped(ti, because) =>
            Some(s"${ti.id}: ${TaskExecResult.skipReason(because)}")
          case TaskExecResult.Cancelled(ti, msg) =>
            Some(s"${ti.id}: cancelled — $msg")
        }
        val hasFailures = errors.nonEmpty

        internals.recordRequestCompleted(
          requestId,
          taskName,
          success = !cancelled && !hasFailures,
          duration,
          callerType,
          error = if errors.nonEmpty then Some(errors.mkString(" | ")) else None,
          outcomes = TaskInvokeOutcome.fromResults(results, targetDurations),
          cancelled = cancelled
        )
        results
      } finally {
        stopWaitingForLocks(requestId, cancelToken)
        internals.transitionToCompleted(requestId)
        acquiredLocks.reverse.foreach { taskInstance =>
          taskInstance.lock.unlock()
          internals.releaseLockHolder(requestId, taskInstance.id)
        }
        DederGlobals.cancellationTokens.remove(requestId, cancelToken)
        // Cancel any pending interrupt — the request completed cooperatively
        Option(DederGlobals.interruptFutures.remove(requestId)).foreach(_.cancel(false))
        DederGlobals.runningTaskThreads.remove(requestId)
      }
    } catch {
      case e: (TaskCancelledException | InterruptedException) if cancelToken.get() =>
        val errMsg = s"Request for task '${taskName}' was cancelled"
        logger.info(errMsg)
        internals.recordRequestCompleted(
          requestId,
          taskName,
          success = false,
          Duration.ofNanos(System.nanoTime() - requestStartNanos),
          callerType,
          error = Some(errMsg),
          cancelled = true
        )
        if !watch then serverNotificationsLogger.add(ServerNotification.RequestFinished(success = false))
        throw TaskEvaluationException(errMsg, e)
      case NonFatal(e) =>
        val duration = Duration.ofNanos(System.nanoTime() - requestStartNanos)
        val errMsg = ErrorMessages.describe(e)
        internals.recordRequestCompleted(
          requestId,
          taskName,
          success = false,
          duration,
          callerType,
          error = Some(errMsg)
        )
        // send notification about failure to client
        serverNotificationsLogger.add(ServerNotification.logError(errMsg, source = Some("server")))
        if !watch then serverNotificationsLogger.add(ServerNotification.RequestFinished(success = false))
        throw TaskEvaluationException(s"Error during execution of task '${taskName}': $errMsg", e)
    } finally {
      DederGlobals.cancellationTokens.remove(requestId, cancelToken)
      inFlightRequests.decrementAndGet()
      lastRequestEndedAt.set(Instant.now())
      retiredPlugins.closeIfIdle()
    }

  private def stopWaitingForLocks(requestId: String, cancelToken: AtomicBoolean): Unit =
    // a cancel may have interrupted this thread after it got the last lock
    if lockWaiters.remove(requestId) != null && cancelToken.get() then Thread.interrupted()

  def cancelRequest(requestId: String): Unit = {
    val token = DederGlobals.cancellationTokens.get(requestId)
    logger.debug(s"Cancelling request ${requestId} with token ${token}")
    if token != null then {
      token.set(true) // Phase 1: cooperative cancellation
      // atomic with stopWaitingForLocks: the thread is never interrupted once it has stopped waiting
      lockWaiters.computeIfPresent(requestId, (_, thread) => { thread.interrupt(); thread })

      // Phase 2: schedule forceful thread interrupt after grace period
      if cancelGracePeriodMs > 0 then {
        val future = DederGlobals.interruptScheduler.schedule(
          new Runnable {
            override def run(): Unit = {
              // Only fire if the request hasn't already completed cooperatively
              if DederGlobals.cancellationTokens.containsKey(requestId) then {
                Option(DederGlobals.runningTaskThreads.get(requestId)).foreach { threads =>
                  logger.info(
                    s"Cancel grace period expired for $requestId, interrupting ${threads.size()} task threads"
                  )
                  threads.forEach { t => t.interrupt() }
                }
              }
            }
          },
          cancelGracePeriodMs,
          TimeUnit.MILLISECONDS
        )
        DederGlobals.interruptFutures.put(requestId, future)
      }
    }
  }

  def cleanModules(moduleSelectors: Seq[String], onOutput: String => Unit): Boolean =
    withStateToClean("modules", onOutput)(outputCleaner.cleanModules(_, moduleSelectors, onOutput))

  def cleanTasks(moduleSelectors: Seq[String], taskPattern: String, onOutput: String => Unit): Boolean =
    withStateToClean("tasks", onOutput)(outputCleaner.cleanTasks(_, moduleSelectors, taskPattern, onOutput))

  private def withStateToClean(what: String, onOutput: String => Unit)(clean: DederProjectStateData => Boolean): Boolean =
    readCurrentOrLastGood match {
      case Left(err) =>
        onOutput(s"✗ Cannot clean $what, project state is not available: $err")
        logger.error(s"Cannot clean $what, project state is not available: ${err}")
        false
      case Right(state) =>
        warnIfUsingLastGood(onOutput)
        clean(state)
    }

  private def runInactiveShutdownChecker(): Unit = {
    var running = true
    while (running && !shutdownStarted) {
      try {
        Thread.sleep(TimeUnit.MINUTES.toMillis(1))
        if (inFlightRequests.get() == 0) {
          val now = Instant.now()
          val lastEnded = lastRequestEndedAt.get()
          val inactiveDuration = Duration.between(lastEnded, now)
          if (inactiveDuration.compareTo(maxInactiveDuration) > 0) {
            logger.info(s"No requests for ${inactiveDuration.toMinutes} minutes, shutting down server.")
            shutdown()
            running = false
          }
        }
      } catch {
        case _: InterruptedException => running = false
        case NonFatal(e) =>
          logger.error(s"Error during inactivity shutdown checker: ${e.getMessage}")
      }
    }
  }

  /** Checks periodically whether the project root directory still exists (e.g. the folder was deleted, or a git
    * worktree was removed). If it's gone, the server is useless — its sockets, lock file and watcher all live under the
    * deleted root — so log the reason and shut down cleanly, instead of lingering until the idle timeout.
    */
  private def runProjectRootChecker(): Unit = {
    var running = true
    while (running && !shutdownStarted) {
      try {
        Thread.sleep(TimeUnit.SECONDS.toMillis(10))
        val projectRoot = DederGlobals.projectRootDir
        if !os.exists(projectRoot) then {
          val msg = s"Project root directory '$projectRoot' was deleted or moved. Shutting down server."
          logger.warn(msg)
          System.err.println(msg)
          shutdown()
          running = false
        }
      } catch {
        case _: InterruptedException => running = false
        case NonFatal(e) =>
          logger.error(s"Error during project root checker: ${e.getMessage}")
      }
    }
  }

  def triggerFileWatchedTasks(changedPaths: Set[os.Path]): Unit =
    watchedTasks.filesChanged(changedPaths)

  def removeWatchedTasks(clientId: String): Unit =
    watchedTasks.removeClient(clientId)

  private def projectNotAvailableMessage(error: String): String = s"Project state is not available: $error"

  def getTabCompletions(commandLine: String, cursorPos: Int): Seq[String] =
    readCurrentOrLastGood match {
      case Left(_) =>
        // State unavailable: use empty dynamic data so static completions (subcommands,
        // flags, shell types, etc.) still work
        val toolNames = BuiltinTool.values.toSeq.map(_.toString)
        new TabCompleter(Seq.empty, Seq.empty, toolNames).complete(commandLine, cursorPos)
      case Right(state) =>
        val toolNames = BuiltinTool.all(state.projectConfig.tools).keys.toSeq
        TabCompleter(state.tasksResolver, toolNames).complete(commandLine, cursorPos)
    }

  def shutdown(): Unit = {
    shutdownStarted = true
    bspConnections.initiateShutdown()
    loadedPlugins.foreach(_.closeClassLoader())
    retiredPlugins.closeAll()
    onShutdown()
  }

  private[deder] def purgeInMemoryCachesImpl(): PurgeCachesResult = {
    // Wait for in-flight requests to drain (10s timeout, 100ms polling)
    val deadline = System.currentTimeMillis() + 10_000
    while inFlightRequests.get() > 0 && System.currentTimeMillis() < deadline do Thread.sleep(100)

    if inFlightRequests.get() > 0 then PurgeCachesResult(0, 0, 0, false)
    else
      val cachesCleared = internals.registry.invalidateAll()
      val bspEntriesRemoved = bspConnections.cleanupCompletedInFlight()
      val historyEntriesRemoved = internals.clearHistory()
      System.gc()
      PurgeCachesResult(cachesCleared, bspEntriesRemoved, historyEntriesRemoved, gcSuggested = true)
  }

  /** One message per configured plugin that failed to load, for the CLI and BSP clients. */
  def pluginLoadWarnings: Seq[String] =
    for plugin <- internals.loadedPlugins; error <- plugin.error.toSeq
    yield s"Plugin '${plugin.id}' not loaded: ${error} (see 'deder plugins')"

  private def pluginsNotLoadedMessage: String =
    (pluginLoadWarnings ++ Seq("No tasks were run. Fix the plugin, or remove it from deder.pkl.")).mkString("\n")

  private def failIfPluginsNotLoaded(): Unit =
    if pluginLoadWarnings.nonEmpty then throw PluginsNotLoadedException(pluginsNotLoadedMessage)

  /** A plugin can load now without a config change, e.g. because the network is back or it was published locally. */
  private def retryFailedPlugins(): Unit = {
    val justLoaded = System.nanoTime() - pluginsLoadedNanos < TimeUnit.SECONDS.toNanos(1)
    if pluginLoadWarnings.nonEmpty && !justLoaded then reloadProject()
  }

  private def notifyBspClientsOfConfigChange(previousModules: Seq[DederProject.DederModule]): Unit = {
    val newModules = readState(useLastGood = true).map(_.projectConfig.modules.asScala.toSeq).getOrElse(Seq.empty)
    bspConnections.notifyBuildTargetsChanged(previousModules, newModules)
  }
}

/** The modules or task selected by a CLI request match nothing. */
private final class InvalidSelectionException(message: String) extends DederException(message)

private final class PluginsNotLoadedException(message: String) extends DederException(message)
