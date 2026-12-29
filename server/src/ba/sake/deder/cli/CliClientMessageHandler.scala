package ba.sake.deder.cli

import java.io.IOException
import java.nio.channels.*
import java.nio.charset.StandardCharsets
import java.util.concurrent.BlockingQueue
import scala.jdk.CollectionConverters.*
import scala.util.boundary
import scala.util.chaining.*
import com.typesafe.scalalogging.StrictLogging
import ba.sake.tupson.JsonRW
import ba.sake.deder.*
import ba.sake.deder.importing.Importer
import io.opentelemetry.api.trace.{Span, SpanBuilder, StatusCode}
import ba.sake.deder.OTEL
import ba.sake.deder.config.DederProject.DederModule
import ba.sake.deder.deps.Dependency
import ba.sake.deder.testing.FailedTests
import org.jgrapht.Graph
import org.jgrapht.graph.DefaultEdge

private case class TaskInfo(
    name: String,
    description: String,
    category: String,
    features: Seq[String]
) derives JsonRW

class CliClientMessageHandler(
    projectState: DederProjectState,
    serverMessages: BlockingQueue[CliServerMessage],
    cliServer: DederCliServer
) extends StrictLogging {

  def handle(message: CliClientMessage): Unit = {
    message match {
      case _: (CliClientMessage.Modules | CliClientMessage.Tasks | CliClientMessage.Plan | CliClientMessage.Exec |
            CliClientMessage.Clean | CliClientMessage.Plugins | CliClientMessage.Tool | CliClientMessage.Doctor) =>
        projectState.reloadProjectIfChanged()
      case _ =>
    }
    message match {
      case m: CliClientMessage.Help     => handleHelp(m)
      case m: CliClientMessage.Version  => handleVersion()
      case m: CliClientMessage.Modules  => handleModules(m)
      case m: CliClientMessage.Tasks    => handleTasks(m)
      case m: CliClientMessage.Plan     => handlePlan(m)
      case m: CliClientMessage.Exec     => handleExec(m)
      case m: CliClientMessage.Cancel   => handleCancel(m)
      case m: CliClientMessage.Clean    => handleClean(m)
      case m: CliClientMessage.Import   => handleImport(m)
      case m: CliClientMessage.Complete => handleComplete(m)
      case m: CliClientMessage.Plugins => handlePlugins(m)
      case m: CliClientMessage.Shutdown => handleShutdown(m)
      case m: CliClientMessage.Tool     => handleTool(m)
      case m: CliClientMessage.Doctor   => handleDoctor(m)
    }
  }

  private def handleHelp(m: CliClientMessage.Help): Unit =
    withCliSpan("help") { span =>
      // keep in sync with the client's GENERAL_HELP (Main.java), shown outside a project
      val defaultHelpText =
        """Deder Build Tool Help:
          |
          |Available commands:
          |  version                 Show client and server versions
          |  modules [options]       List modules
          |  tasks [options]         List tasks
          |  plugins [options]       List configured plugins
          |  plan [options]          Show execution plan for a task
          |  exec [options]          Execute a task
          |  clean [options]         Clean modules
          |  bsp install             Generate BSP configuration for this project
          |  bsp                     Start BSP server for this project
          |  api                     Connect stdin/stdout to the Deder Tooling Protocol (JSON-RPC, one message per line)
          |  new <name> [options]    Create a new project from a template
          |  import [options]        Import from other build tool
          |  complete [options]      Generate shell completion script
          |  tool [options]          Launch a server-level tool
          |  doctor                  Diagnose common setup problems
          |  shutdown [options]      Shutdown the server (--all: servers of all projects)
          |
          |Use help -c <command> for more details about each command.
          |""".stripMargin

      def fail(error: String): Unit = {
        span.setStatus(StatusCode.ERROR)
        span.setAttribute("error", error)
        serverMessages.put(CliServerMessage.Log(error, LogLevel.ERROR))
        serverMessages.put(CliServerMessage.Exit(1))
      }

      if m.args.isEmpty || m.args == Seq("--help") || m.args == Seq("-h") then {
        serverMessages.put(CliServerMessage.Output(defaultHelpText))
        serverMessages.put(CliServerMessage.Exit(0))
      } else mainargs.Parser[DederCliHelpOptions].constructEither(m.args, autoPrintHelpAndExit = None) match {
        case Left(error) => fail(error)
        case Right(cliOptions) =>
          span.setAttribute("cli.command", cliOptions.command)
          val commandHelp = cliOptions.command match {
            case "version" => "Shows the Deder version."
            case "modules" => mainargs.Parser[DederCliModulesOptions].helpText()
            case "tasks" => mainargs.Parser[DederCliTasksOptions].helpText()
            case "plugins" => mainargs.Parser[DederCliPluginsOptions].helpText()
            case "plan" => mainargs.Parser[DederCliPlanOptions].helpText()
            case "exec" => mainargs.Parser[DederCliExecOptions].helpText()
            case "clean" => mainargs.Parser[DederCliCleanOptions].helpText()
            case "import" => mainargs.Parser[DederCliImportOptions].helpText()
            case "complete" => mainargs.Parser[DederCliCompleteOptions].helpText()
            case "shutdown" =>
              """Shuts down the Deder server of this project.
                |  --all        Shut down all your Deder servers, of every project, including busy ones
                |  --dry-run    With --all: only list the servers, don't stop them""".stripMargin
            case "doctor" => "Diagnoses common setup problems. Exits with 1 if any check fails."
            case "tool" => mainargs.Parser[DederCliToolOptions].helpText()
            case "bsp" =>
              """Starts the BSP server for this project, used by IDEs.
                |  bsp install    Generate BSP configuration for this project""".stripMargin
            case "api"  => "Connects stdin/stdout to the Deder Tooling Protocol (JSON-RPC, one message per line)."
            case "new"  => "Creates a new project from a template. Run 'deder new --help' for its options."
            case "help" => defaultHelpText
            case _      => ""
          }
          if commandHelp.isEmpty then
            fail(s"Unknown command '${cliOptions.command}'. Run 'deder help' to see available commands.")
          else {
            serverMessages.put(CliServerMessage.Output(commandHelp))
            serverMessages.put(CliServerMessage.Exit(0))
          }
      }
    }

  private def handleVersion(): Unit =
    withCliSpan("version") { _ =>
      serverMessages.put(CliServerMessage.Output(s"Server version: ${DederGlobals.version}"))
      serverMessages.put(CliServerMessage.Exit(0))
    }

  private def handleModules(m: CliClientMessage.Modules): Unit =
    if !ifHelpThenShow(m.args, mainargs.Parser[DederCliModulesOptions].helpText()) then
      mainargs.Parser[DederCliModulesOptions].constructEither(m.args, autoPrintHelpAndExit = None) match {
        case Left(error) =>
          withCliSpan("modules") { span =>
            span.setStatus(StatusCode.ERROR)
            span.setAttribute("error", error)
            serverMessages.put(CliServerMessage.Log(error, LogLevel.ERROR))
            serverMessages.put(CliServerMessage.Exit(1))
          }
        case Right(cliOptions) =>
          withCliSpan("modules", _.setAttribute("cli.moduleFilters", cliOptions.modules.mkString(","))
              .setAttribute("cli.depthDown", cliOptions.effectiveDepthDown)
              .setAttribute("cli.depthUp", cliOptions.effectiveDepthUp)) { span =>
            projectState.readState(useLastGood = false) match {
              case Left(error) =>
                span.setStatus(StatusCode.ERROR)
                span.setAttribute("error", error)
                serverMessages.put(CliServerMessage.Log(error, LogLevel.ERROR))
                serverMessages.put(CliServerMessage.Exit(1))
              case Right(state) =>
                val depthDown = cliOptions.effectiveDepthDown
                val depthUp = cliOptions.effectiveDepthUp
                if depthDown < 0 || depthUp < 0 then {
                  val errMsg = "--depth-down and --depth-up must be non-negative"
                  span.setStatus(StatusCode.ERROR)
                  span.setAttribute("error", errMsg)
                  serverMessages.put(CliServerMessage.Log(errMsg, LogLevel.ERROR))
                  serverMessages.put(CliServerMessage.Exit(1))
                } else {
                  val fullGraph = state.tasksResolver.modulesGraph
                  val graphToRender =
                    if cliOptions.modules.isEmpty && depthDown == Int.MaxValue && depthUp == Int.MaxValue
                    then Right(fullGraph)
                    else {
                      val focalResult =
                        if cliOptions.modules.isEmpty then Right(state.tasksResolver.allModules.toSeq)
                        else
                          WildcardUtils.getMatchesOrRecommendations(
                            state.tasksResolver.allModules.map(_.id),
                            cliOptions.modules
                          ) match {
                            case Left(recommendations) =>
                              val msg =
                                if recommendations.isEmpty then
                                  s"No modules found for selectors: ${cliOptions.modules.mkString(", ")}"
                                else s"No modules found, did you mean: ${recommendations.mkString(", ")} ?"
                              Left(msg)
                            case Right(ids) =>
                              Right(ids.flatMap(id => state.tasksResolver.modulesMap.get(id)))
                          }
                      focalResult.map { focalModules =>
                        GraphUtils.subgraphAround(
                          fullGraph,
                          focalModules.toSet,
                          depthDown,
                          depthUp
                        )
                      }
                    }
                  graphToRender match {
                    case Left(errorMsg) =>
                      span.setStatus(StatusCode.ERROR)
                      span.setAttribute("error", errorMsg)
                      serverMessages.put(CliServerMessage.Log(errorMsg, LogLevel.ERROR))
                      serverMessages.put(CliServerMessage.Exit(1))
                    case Right(graph) =>
                      val filteredModules = graph.vertexSet().asScala.toSeq.sortBy(_.id)
                      val modulesOutput = ModulesOutput(filteredModules.map(_.id), graph, RequestContext.current.get().noColor)
                      val output = OutputFormat.render(modulesOutput, cliOptions.format)
                      serverMessages.put(CliServerMessage.Output(output))
                      serverMessages.put(CliServerMessage.Exit(0))
                  }
                }
            }
          }
      }

  private def handleTasks(m: CliClientMessage.Tasks): Unit = boundary {
    if !ifHelpThenShow(m.args, mainargs.Parser[DederCliTasksOptions].helpText()) then
      mainargs.Parser[DederCliTasksOptions].constructEither(m.args, autoPrintHelpAndExit = None) match {
        case Left(error) =>
          withCliSpan("tasks") { span =>
            span.setStatus(StatusCode.ERROR)
            span.setAttribute("error", error)
            serverMessages.put(CliServerMessage.Log(error, LogLevel.ERROR))
            serverMessages.put(CliServerMessage.Exit(1))
          }
        case Right(cliOptions) =>
          withCliSpan("tasks", _.setAttribute("cli.modules", cliOptions.modules.mkString(","))) { span =>
            projectState.readState(useLastGood = false) match {
              case Left(error) =>
                span.setStatus(StatusCode.ERROR)
                span.setAttribute("error", error)
                serverMessages.put(CliServerMessage.Log(error, LogLevel.ERROR))
                serverMessages.put(CliServerMessage.Exit(1))
              case Right(state) =>
                val allModuleIds = state.tasksResolver.allModules.map(_.id)
                val selectedModuleIds =
                  if cliOptions.modules.isEmpty then allModuleIds
                  else
                    WildcardUtils.getMatchesOrRecommendations(allModuleIds, cliOptions.modules) match {
                      case Left(recommendations) =>
                        val msg =
                          if recommendations.isEmpty then
                            s"No modules found for selectors: ${cliOptions.modules.mkString(", ")}"
                          else s"No modules found, did you mean: ${recommendations.mkString(", ")} ?"
                        span.setStatus(StatusCode.ERROR)
                        span.setAttribute("error", msg)
                        serverMessages.put(CliServerMessage.Log(msg, LogLevel.ERROR))
                        serverMessages.put(CliServerMessage.Exit(1))
                        boundary.break()
                      case Right(ids) => ids
                    }
                val selectedModuleSet = selectedModuleIds.toSet
                val taskInfosPerModule = state.tasksResolver.publicTaskInstancesPerModule.map {
                  case (moduleId, tasks) =>
                    moduleId -> tasks.map { ti =>
                      TaskInfo(
                        ti.task.name,
                        ti.task.description,
                        ti.task.category,
                        ti.task.featureTags.map(_.jsonKey).toSeq
                      )
                    }
                }.filter { case (moduleId, _) => selectedModuleSet.contains(moduleId) }
                val groups = state.tasksResolver.publicTaskInstancesPerModule
                  .filter { case (moduleId, _) => selectedModuleSet.contains(moduleId) }
                val selectedVertices = groups.values.flatten.toSet.asJava
                val graph = new org.jgrapht.graph.AsSubgraph(
                  state.tasksResolver.publicTaskInstancesGraph,
                  selectedVertices
                )
                val tasksOutput = TasksOutput(
                  taskInfosPerModule,
                  graph,
                  groups,
                  RequestContext.current.get().noColor
                )
                val output = OutputFormat.render(tasksOutput, cliOptions.format)
                serverMessages.put(CliServerMessage.Output(output))
                serverMessages.put(CliServerMessage.Exit(0))
            }
          }
      }
  }

  private def handlePlugins(m: CliClientMessage.Plugins): Unit =
    if !ifHelpThenShow(m.args, mainargs.Parser[DederCliPluginsOptions].helpText()) then
      mainargs.Parser[DederCliPluginsOptions].constructEither(m.args, autoPrintHelpAndExit = None) match {
        case Left(error) =>
          withCliSpan("plugins") { span =>
            span.setStatus(StatusCode.ERROR)
            span.setAttribute("error", error)
            serverMessages.put(CliServerMessage.Log(error, LogLevel.ERROR))
            serverMessages.put(CliServerMessage.Exit(1))
          }
        case Right(cliOptions) =>
          withCliSpan("plugins") { span =>
            cliOptions.format match
              case OutputFormat.Dot | OutputFormat.Mermaid =>
                span.setStatus(StatusCode.ERROR)
                span.setAttribute("error", "unsupported output format")
                serverMessages.put(CliServerMessage.Log("Format not supported for plugins (try plain, json, or densejson)", LogLevel.ERROR))
                serverMessages.put(CliServerMessage.Exit(1))
              case _ =>
                val configError = projectState.readState(useLastGood = false).left.toOption
                configError.foreach { error =>
                  span.setStatus(StatusCode.ERROR)
                  span.setAttribute("error", error)
                  serverMessages.put(
                    CliServerMessage.Log(s"$error\nShowing plugins of the last valid configuration.", LogLevel.ERROR)
                  )
                }
                val output = projectState.readState(useLastGood = true) match {
                  case Left(_) =>
                    // Can't read project config, fall back to just loaded plugins
                    val plugins = projectState.internals.loadedPlugins
                    OutputFormat.render(PluginsOutput(plugins), cliOptions.format)
                  case Right(state) =>
                    // Show ALL configured plugins, cross-referenced with loaded+error info
                    val configuredIds = state.projectConfig.plugins.asScala.map(_.id).toSeq
                    val loadedMap = projectState.internals.loadedPlugins.map(p => p.id -> p).toMap
                    val allPlugins = configuredIds.map { id =>
                      loadedMap.getOrElse(id, LoadedPluginInfo(id, Seq.empty, Some("Not loaded")))
                    }
                    OutputFormat.render(PluginsOutput(allPlugins), cliOptions.format)
                }
                serverMessages.put(CliServerMessage.Output(output))
                serverMessages.put(CliServerMessage.Exit(if configError.isEmpty then 0 else 1))
          }
      }

  private def handlePlan(m: CliClientMessage.Plan): Unit = boundary {
    if !ifHelpThenShow(m.args, mainargs.Parser[DederCliPlanOptions].helpText()) then
      mainargs.Parser[DederCliPlanOptions].constructEither(m.args, autoPrintHelpAndExit = None) match {
        case Left(error) =>
          withCliSpan("plan") { span =>
            span.setStatus(StatusCode.ERROR)
            span.setAttribute("error", error)
            serverMessages.put(CliServerMessage.Log(error, LogLevel.ERROR))
            serverMessages.put(CliServerMessage.Exit(1))
          }
        case Right(cliOptions) =>
          withCliSpan("plan", _.setAttribute("cli.task", cliOptions.task)
              .setAttribute("cli.moduleFilters", cliOptions.modules.mkString(","))) { span =>
            projectState.readState(useLastGood = false) match {
              case Left(error) =>
                span.setStatus(StatusCode.ERROR)
                span.setAttribute("error", error)
                serverMessages.put(CliServerMessage.Log(error, LogLevel.ERROR))
                serverMessages.put(CliServerMessage.Exit(1))
              case Right(state) =>
                val selectedModuleIds =
                  if cliOptions.modules.isEmpty then state.tasksResolver.allModules.map(_.id)
                  else
                    WildcardUtils.getMatchesOrRecommendations(
                      state.tasksResolver.allModules.map(_.id),
                      cliOptions.modules
                    ) match {
                      case Left(recommendations) =>
                        val msg =
                          if recommendations.isEmpty then
                            s"No modules found for selectors: ${cliOptions.modules.mkString(", ")}"
                          else s"No modules found, did you mean: ${recommendations.mkString(", ")} ?"
                        span.setStatus(StatusCode.ERROR)
                        span.setAttribute("error", msg)
                        serverMessages.put(CliServerMessage.Log(msg, LogLevel.ERROR))
                        serverMessages.put(CliServerMessage.Exit(1))
                        boundary.break()
                      case Right(ids) => ids
                    }
                state.executionPlanner.getTaskInstances(selectedModuleIds, cliOptions.task) match {
                  case Left(recommendations) =>
                    val msg =
                      if recommendations.isEmpty then s"No '${cliOptions.task}' tasks found"
                      else s"No '${cliOptions.task}' tasks found, did you mean: ${recommendations.mkString(", ")} ?"
                    span.setStatus(StatusCode.ERROR)
                    span.setAttribute("error", msg)
                    serverMessages.put(CliServerMessage.Log(msg, LogLevel.ERROR))
                    serverMessages.put(CliServerMessage.Exit(1))
                  case Right(validModuleTasks) =>
                    val validModuleIds = validModuleTasks.map(_._1)
                    val tasksExecStages = state.executionPlanner.getExecStages(validModuleIds, cliOptions.task)
                    val tasksExecSubgraph = state.executionPlanner.getExecSubgraph(validModuleIds, cliOptions.task)
                    val publicSubgraph = GraphUtils.projectPublic(tasksExecSubgraph, !_.task.internal)
                    val stageByTask = tasksExecStages.zipWithIndex.flatMap { case (stage, stageIdx) =>
                      stage.map(_ -> stageIdx)
                    }.toMap
                    val publicStagesWithIdx = tasksExecStages.zipWithIndex.flatMap { case (stage, idx) =>
                      val publicStage = stage.filter(!_.task.internal)
                      Option.when(publicStage.nonEmpty)(idx -> publicStage.map(_.id))
                    }
                    val groups = publicSubgraph.vertexSet().asScala.toSeq.groupBy(_.moduleId)
                    val planOutput = PlanOutput(publicStagesWithIdx, publicSubgraph, groups, stageByTask)
                    val output = OutputFormat.render(planOutput, cliOptions.format)
                    serverMessages.put(CliServerMessage.Output(output))
                    serverMessages.put(CliServerMessage.Exit(0))
                }
            }
          }
      }
  }

  private def handleExec(m: CliClientMessage.Exec): Unit =
    if !ifHelpThenShow(m.args, mainargs.Parser[DederCliExecOptions].helpText()) then
      CliClientMessageHandler.parseExecOptions(m.args) match {
        case Left(error) =>
          withCliSpan("exec") { span =>
            span.setStatus(StatusCode.ERROR)
            span.setAttribute("error", error)
            serverMessages.put(CliServerMessage.Log(error, LogLevel.ERROR))
            serverMessages.put(CliServerMessage.Exit(1))
          }
        case Right(cliOptions) =>
          val ctx = RequestContext.current.get()
          withCliSpan(s"exec.${cliOptions.task}", _.setAttribute("cli.task", cliOptions.task)
              .setAttribute("cli.moduleIds", cliOptions.modules.mkString(","))
              .setAttribute("cli.watch", cliOptions.watch.value)
              .setAttribute("cli.format", ctx.outputFormat.toString)) { _ =>
            val heartbeat = new CliExecHeartbeat(emit = serverMessages.put, ctx = ctx)
            val compileProgressEnabled =
              DederGlobals.compileProgressIntervalMs > 0L &&
                cliOptions.logLevel.ordinal >= LogLevel.INFO.ordinal
            val compileProgressInterval =
              if compileProgressEnabled then DederGlobals.compileProgressIntervalMs else 0L
            val compileProgress = new CliCompileProgress(
              intervalMs = compileProgressInterval,
              emit = message => {
                heartbeat.recordActivity()
                serverMessages.put(message)
              },
              ctx = ctx
            )
            try
              val notificationCallback: ServerNotification => Unit = {
                case logMsg: ServerNotification.Log if logMsg.level.ordinal > cliOptions.logLevel.ordinal =>
                // skip
                case sn =>
                  val handledByCompileProgress = compileProgress.handle(sn)
                  if !handledByCompileProgress then {
                    heartbeat.recordServerNotification(sn)
                    // pass ctx explicitly: notifications may come from non-Ox threads (e.g. forked test output)
                    CliServerMessage.fromServerNotification(sn, ctx).foreach(serverMessages.put)
                  }
              }
              val serverNotificationsLogger = ServerNotificationsLogger(notificationCallback)
              CliClientMessageHandler.misplacedExecOptions(cliOptions.args.value).foreach { opt =>
                serverMessages.put(
                  CliServerMessage.Log(
                    s"Warning: '$opt' comes after task arguments, so it is passed to the task, not to deder. " +
                      "Put deder options before task arguments.",
                    LogLevel.WARNING
                  )
                )
              }
              val taskArgs =
                if cliOptions.args.value.headOption == Some("--") then cliOptions.args.value.tail
                else cliOptions.args.value
              val argss = (if cliOptions.failed.value then Seq(FailedTests.Flag) else Seq.empty) ++ taskArgs
              projectState.executeCLI(
                cliOptions.modules,
                cliOptions.task,
                args = argss,
                serverNotificationsLogger,
                startWatch = cliOptions.watch.value,
                exitOnEnd = !cliOptions.watch.value,
                watch = cliOptions.watch.value,
              )
            finally
              heartbeat.close()
          }
      }

  private def handleCancel(m: CliClientMessage.Cancel): Unit =
    withCliSpan("cancel", _.setAttribute("cli.targetRequestId", m.requestId)) { _ =>
      projectState.cancelRequest(m.requestId)
      serverMessages.put(CliServerMessage.Exit(130))
    }

  private def handleClean(m: CliClientMessage.Clean): Unit =
    if !ifHelpThenShow(m.args, mainargs.Parser[DederCliCleanOptions].helpText()) then
      mainargs.Parser[DederCliCleanOptions].constructEither(m.args, autoPrintHelpAndExit = None) match {
        case Left(error) =>
          withCliSpan("clean") { span =>
            span.setStatus(StatusCode.ERROR)
            span.setAttribute("error", error)
            serverMessages.put(CliServerMessage.Log(error, LogLevel.ERROR))
            serverMessages.put(CliServerMessage.Exit(1))
          }
        case Right(cliOptions) =>
          withCliSpan("clean", _.setAttribute("cli.moduleFilters", cliOptions.modules.mkString(","))
              .pipe(b => cliOptions.task.fold(b)(t => b.setAttribute("cli.task", t)))) { span =>
            val onOutput: String => Unit = msg => serverMessages.put(CliServerMessage.Output(msg))
            val success = cliOptions.task match {
              case Some(taskName) =>
                projectState.cleanTasks(cliOptions.modules, taskName, onOutput)
              case None =>
                projectState.cleanModules(cliOptions.modules, onOutput)
            }
            if !success then
              span.setStatus(StatusCode.ERROR)
              span.setAttribute("error", "clean operation failed")
            serverMessages.put(CliServerMessage.Exit(if success then 0 else 1))
          }
      }

  private def handleImport(m: CliClientMessage.Import): Unit =
    if !ifHelpThenShow(m.args, mainargs.Parser[DederCliImportOptions].helpText()) then
      mainargs.Parser[DederCliImportOptions].constructEither(m.args, autoPrintHelpAndExit = None) match {
        case Left(error) =>
          withCliSpan("import") { span =>
            span.setStatus(StatusCode.ERROR)
            span.setAttribute("error", error)
            serverMessages.put(CliServerMessage.Log(error, LogLevel.ERROR))
            serverMessages.put(CliServerMessage.Exit(1))
          }
        case Right(cliOptions) =>
          withCliSpan("import", _.setAttribute("cli.from", cliOptions.from.map(_.cliName).toString)) { span =>
            val notificationCallback: ServerNotification => Unit = { sn =>
              CliServerMessage.fromServerNotification(sn).foreach(serverMessages.put)
            }
            val serverNotificationsLogger = ServerNotificationsLogger(notificationCallback)
            val importer = new Importer(serverNotificationsLogger)
            try {
              importer.doImport(cliOptions.from, moveFiles = cliOptions.moveFiles.value)
              // don't wait for the file watcher: the next command may come before it notices the new deder.pkl
              projectState.reloadProject()
              serverMessages.put(CliServerMessage.Exit(0))
            } catch {
              case e: Exception =>
                logger.error("Import failed", e)
                span.setStatus(StatusCode.ERROR)
                span.setAttribute("error", e.getMessage)
                serverMessages.put(CliServerMessage.Log(e.getMessage, LogLevel.ERROR))
                serverMessages.put(CliServerMessage.Exit(1))
            }
          }
      }

  private def handleComplete(m: CliClientMessage.Complete): Unit =
    if !ifHelpThenShow(m.args, mainargs.Parser[DederCliCompleteOptions].helpText()) then
      mainargs.Parser[DederCliCompleteOptions].constructEither(m.args, autoPrintHelpAndExit = None) match {
        case Left(error) =>
          withCliSpan("complete") { span =>
            span.setStatus(StatusCode.ERROR)
            span.setAttribute("error", error)
            serverMessages.put(CliServerMessage.Log(error, LogLevel.ERROR))
            serverMessages.put(CliServerMessage.Exit(1))
          }
        case Right(cliOptions) =>
          withCliSpan("complete", _.setAttribute("cli.shell", cliOptions.shell.toString)
              .pipe(b => cliOptions.commandLine.fold(b)(c => b.setAttribute("cli.commandLine", c)))) { _ =>
            val res = if cliOptions.output.value then {
              cliOptions.shell match {
                case ShellType.bash       => TabCompleter.bashScript
                case ShellType.zsh        => TabCompleter.zshScript
                case ShellType.fish       => TabCompleter.fishScript
                case ShellType.powershell => TabCompleter.powershellScript
              }
            } else {
              val tabCompletions =
                projectState.getTabCompletions(
                  cliOptions.commandLine.getOrElse(""),
                  cliOptions.cursorPos.getOrElse(-1)
                )
              tabCompletions.mkString(" ")
            }
            serverMessages.put(CliServerMessage.Output(res))
            serverMessages.put(CliServerMessage.Exit(0))
          }
      }

  private def handleShutdown(m: CliClientMessage.Shutdown): Unit =
    withCliSpan("shutdown") { _ =>
      val ctx = RequestContext.current.get()
      val clientId = ctx.clientId
      logger.info(s"Client $clientId requested server shutdown.")
      serverMessages.put(CliServerMessage.Log("Deder server is shutting down...", LogLevel.INFO))
      serverMessages.put(CliServerMessage.Exit(0, serverShuttingDown = true))
      Thread.sleep(100) // let the messages be sent to CLI client

      // Stop accepting new CLI connections immediately — prevents new clients from
      // connecting to this dying server during the flush sleep below
      cliServer.stopAccepting()

      projectState.bspConnections.initiateShutdown()
      Thread.sleep(500) // flush window for BSP clients to process disconnect
      projectState.shutdown()
    }

  private def handleTool(m: CliClientMessage.Tool): Unit =
    withCliSpan("tool") { span =>
      if m.args == Seq("--help") || m.args == Seq("-h") then
        serverMessages.put(CliServerMessage.Output(mainargs.Parser[DederCliToolOptions].helpText()))
        serverMessages.put(CliServerMessage.Exit(0))
      else
        val (toolName, toolArgs) = m.args match
          case Seq() => (None, Seq.empty)
          case "--" +: rest => (None, rest) // deder tool -- --port 8080
          case name +: rest if !name.startsWith("-") => (Some(name), rest)
          case other => (None, other)
        if toolName.isEmpty && m.args.headOption.exists(a => a.startsWith("-") && a != "--") then
          val error = s"Unknown option '${m.args.head}'. Usage: deder tool <name> -- <tool arguments>"
          span.setStatus(StatusCode.ERROR)
          span.setAttribute("error", error)
          serverMessages.put(CliServerMessage.Log(error, LogLevel.ERROR))
          serverMessages.put(CliServerMessage.Exit(1))
        else projectState.readState(useLastGood = true) match {
          case Left(error) =>
            span.setStatus(StatusCode.ERROR)
            span.setAttribute("error", error)
            serverMessages.put(CliServerMessage.Log(s"Failed to load project config: $error", LogLevel.ERROR))
            serverMessages.put(CliServerMessage.Exit(1))
          case Right(state) =>
            projectState.warnIfUsingLastGood(msg => serverMessages.put(CliServerMessage.Log(msg, LogLevel.WARNING)))
            val configuredTools = Option(state.projectConfig.tools).map(_.asScala.toMap).getOrElse(Map.empty)
            val allTools = BuiltinTool.all(state.projectConfig.tools)
            toolName match {
              case None =>
                val listing = allTools.map { case (name, desc) =>
                  if desc.isEmpty then s"  $name" else s"  $name — $desc"
                }.mkString("Available tools:\n", "\n", "\n")
                serverMessages.put(CliServerMessage.Output(listing))
                serverMessages.put(CliServerMessage.Exit(0))
              case Some(name) =>
                // a configured tool replaces the built-in one of the same name
                val launch = configuredTools.get(name) match {
                  case Some(tool) =>
                    if BuiltinTool.find(name).isDefined then
                      serverMessages.put(CliServerMessage.Log(
                        s"Tool '$name' from deder.pkl (${tool.deps.asScala.mkString(", ")}) replaces the built-in one; " +
                          "remove it from `tools` to use the built-in tool",
                        LogLevel.WARNING
                      ))
                    val dependencies = tool.deps.asScala.toSeq.map(Dependency.make(_, "3.7.4"))
                    val jars = state.dependencyResolver.fetchFiles(dependencies)
                    Some(("java", jars, tool.mainClass, tool.args.asScala.toSeq))
                  case None =>
                    BuiltinTool.find(name).map { tool =>
                      (BuiltinTool.serverJava, BuiltinTool.serverClasspath, tool.mainClass, Seq.empty)
                    }
                }
                launch match {
                  case None =>
                    serverMessages.put(CliServerMessage.Log(
                      s"Tool '$name' not found. Available tools: ${allTools.keys.mkString(", ")}", LogLevel.ERROR))
                    serverMessages.put(CliServerMessage.Exit(1))
                  case Some((java, classpath, mainClass, configuredArgs)) =>
                    // strip "--" separator if present
                    val extraArgs =
                      if toolArgs.headOption == Some("--") then toolArgs.tail
                      else toolArgs
                    val argfileDir = DederGlobals.projectRootDir / ".deder" / "out" / ".tool" / name
                    val argfile = Argfile.write(argfileDir, name, Seq.empty, Classpath(classpath),
                      mainClass = mainClass, args = configuredArgs)
                    val cmd = Seq(java, s"@${argfile}") ++ extraArgs
                    serverMessages.put(CliServerMessage.RunSubprocess(cmd, Map.empty, watch = false))
                    serverMessages.put(CliServerMessage.Exit(0))
                }
            }
        }
    }

  private def handleDoctor(m: CliClientMessage.Doctor): Unit =
    withCliSpan("doctor") { span =>
      val checks = DoctorChecks.run(projectState, m.clientVersion)
      val serverFailed = checks.exists(_.status == DoctorChecks.Status.FAIL)
      if serverFailed then span.setStatus(StatusCode.ERROR)
      serverMessages.put(CliServerMessage.Output("Server checks:\n" + DoctorChecks.render(checks)))
      val failed = serverFailed || m.clientChecksFailed
      val summary = if failed then "\nSome checks failed, see above." else "\nNo problems found."
      serverMessages.put(CliServerMessage.Output(summary))
      serverMessages.put(CliServerMessage.Exit(if failed then 1 else 0))
    }

  // --- OTEL span helpers ---

  private def withCliSpan(spanName: String, extraAttrs: SpanBuilder => SpanBuilder = identity)(body: Span => Unit): Unit = {
    val ctx = RequestContext.current.get()
    OTEL.withSpan(s"cli.$spanName")(
      _.setAttribute("clientId", ctx.clientId)
        .setAttribute("request.id", ctx.requestId)
        .pipe(extraAttrs)
    )(body)
  }

  private def ifHelpThenShow(args: Seq[String], helpText: => String): Boolean =
    if args == Seq("--help") || args == Seq("-h") then {
      serverMessages.put(CliServerMessage.Output(helpText))
      serverMessages.put(CliServerMessage.Exit(0))
      true
    } else false
}

object CliClientMessageHandler {

  // keep in sync with DederCliExecOptions
  private val execOptions =
    Set("-t", "--task", "-m", "--modules", "-l", "--log-level", "-f", "--format", "-w", "--watch", "--failed", "--no-color")

  private val testTasks = Seq("test", "testInMemory")

  /** Parses exec options. mainargs stops at the first argument it doesn't know and passes the rest to the task, so a
    * mistyped option (`--wacth`) would be silently ignored: fail instead. Task args that look like options go after `--`.
    */
  private[cli] def parseExecOptions(args: Seq[String]): Either[String, DederCliExecOptions] =
    mainargs.Parser[DederCliExecOptions].constructEither(args, autoPrintHelpAndExit = None).flatMap { options =>
      options.args.value.headOption.filter(arg => arg.startsWith("-") && arg != "-" && arg != "--") match {
        case None if options.failed.value && !testTasks.contains(options.task) =>
          Left(s"Option '--failed' works only with tasks ${testTasks.mkString(" and ")}, not with '${options.task}'")
        case None => Right(options)
        case Some(arg) =>
          val name = arg.takeWhile(_ != '=')
          // short options are all one letter apart, a suggestion would be a random guess
          val suggestion =
            if name.startsWith("--") then
              StringUtils.recommend(name, execOptions.toSeq.filter(_.startsWith("--")).sorted).headOption
            else None
          Left(
            s"Unknown option '$arg'." + suggestion.fold("")(s => s" Did you mean '$s'?") +
              s" To pass it to the task, put it after `--`: deder exec -t ${options.task} -- $arg"
          )
      }
    }

  /** Deder exec options that ended up among the task args (mainargs passes everything after the first task arg to
    * the task). Args after an explicit `--` are meant for the task and not checked.
    */
  private[cli] def misplacedExecOptions(taskArgs: Seq[String]): Seq[String] =
    taskArgs
      .takeWhile(_ != "--")
      .filter(arg => execOptions.contains(arg.takeWhile(_ != '=')))
      .distinct
  val planMermaidStagePalette: Seq[String] = Seq(
    "fill:#e8f0fe,stroke:#1a73e8,color:#0b1f44",
    "fill:#e6f4ea,stroke:#137333,color:#0d2e1a",
    "fill:#fef7e0,stroke:#ea8600,color:#3a2500",
    "fill:#fce8e6,stroke:#c5221f,color:#3a0d0c",
    "fill:#f3e8fd,stroke:#9334e6,color:#2c0b4a",
    "fill:#e8eaed,stroke:#5f6368,color:#202124"
  )
}

// --- Output case classes & typeclass instances ---

private case class ModulesOutput(
    moduleIds: Seq[String],
    graph: Graph[DederModule, DefaultEdge],
    noColor: Boolean
)
private object ModulesOutput:
  given JsonRW[ModulesOutput] =
    JsonRW[Seq[String]].bimap[ModulesOutput](_ => throw UnsupportedOperationException("ModulesOutput is write-only"))(_.moduleIds)

  given PlainTextWritable[ModulesOutput] with
    def write(value: ModulesOutput): String =
      val modulesById = value.graph.vertexSet().asScala.map(m => m.id -> m).toMap
      val idWidth = value.moduleIds.map(_.length).maxOption.getOrElse(0)
      value.moduleIds
        .map { id =>
          val description = modulesById.get(id).map(describe).getOrElse("")
          // pad outside the color codes, so they don't count towards the column width
          val coloredId = ModuleColors.colorize(id, value.noColor)
          if description.isEmpty then coloredId else coloredId + " " * (idWidth - id.length) + "   " + description
        }
        .mkString("\n")

  given DotWritable[ModulesOutput] with
    def write(value: ModulesOutput): String =
      GraphUtils.generateDOT(value.graph, v => v.id, v => Map("label" -> label(v, "\\n")))

  given MermaidWritable[ModulesOutput] with
    def write(value: ModulesOutput): String =
      GraphUtils.generateMermaid(value.graph, v => v.id, v => label(v, "<br/>"))

  private def label(module: DederModule, lineBreak: String): String =
    val description = describe(module)
    if description.isEmpty then module.id else module.id + lineBreak + description

  /** Short human description of a module's platform and versions, e.g. "Scala.js 1.22.0 · Scala 3.9.0 · test". */
  private[cli] def describe(module: DederModule): String =
    import ba.sake.deder.config.DederProject.*
    val platform = module match
      case m: ScalaJsModule     => Seq(s"Scala.js ${m.scalaJsVersion}", s"Scala ${m.scalaVersion}")
      case m: ScalaNativeModule => Seq(s"Scala Native ${m.scalaNativeVersion}", s"Scala ${m.scalaVersion}")
      case m: ScalaModule       => Seq(s"Scala ${m.scalaVersion}")
      case _                    => Seq.empty
    val javaVersion = module match
      case m: JavaModule => Option(m.javaVersion).map(v => s"Java $v")
      case _             => None
    // pure Java modules always say "Java", Scala modules mention Java only when a target is set
    val javaPart = if platform.isEmpty then javaVersion.orElse(Some("Java")) else javaVersion
    val test = Option.when(module.`type`.name.endsWith("_TEST"))("test")
    (platform ++ javaPart ++ test).mkString(" · ")

private case class TasksOutput(
    taskInfosPerModule: Map[String, Seq[TaskInfo]],
    graph: Graph[TaskInstance, DefaultEdge],
    groups: Map[String, Seq[TaskInstance]],
    noColor: Boolean
)
private object TasksOutput:
  given JsonRW[TasksOutput] =
    JsonRW[Map[String, Seq[TaskInfo]]].bimap[TasksOutput](_ => throw UnsupportedOperationException("TasksOutput is write-only"))(_.taskInfosPerModule)

  given PlainTextWritable[TasksOutput] with
    def write(value: TasksOutput): String =
      val sortedGroupIds = value.groups.keys.toSeq.sorted
      val categoryOrder = Seq(
        "Build", "Configuration", "Dependencies", "Verification",
        "Run", "Publishing", "REPL", "Scala.js", "Scala Native", "GraalVM"
      )
      val modulesWithTasks = sortedGroupIds.map { groupId =>
        val moduleTasks = value.groups(groupId).map(_.task)
        // widths are shared by all categories of a module so its columns line up;
        // each tag emoji is 2 columns wide, plus a separating space
        val tagCount = moduleTasks.map(_.featureTags.size).maxOption.getOrElse(0)
        val taskNameWidth = moduleTasks.map(_.name.length).maxOption.getOrElse(0)
        val grouped = moduleTasks.groupBy(t => if t.category.isEmpty then "Other" else t.category)
        val sortedCategories = categoryOrder.filter(grouped.contains) ++
          grouped.keys.filterNot(categoryOrder.contains).toSeq.sorted
        val categoryLines = sortedCategories.flatMap { cat =>
          val sortedTasks = grouped(cat).toSeq.sortBy(_.name)
          val taskNames = sortedTasks.map { task =>
            val tagPrefix = task.featureTags.map(ft => s"${ft.emoji} ").mkString
            val tagPadding = "   " * (tagCount - task.featureTags.size)
            val description = task.description.trim
            val paddedName = if description.nonEmpty then task.name.padTo(taskNameWidth, ' ') else task.name
            val suffix = if description.nonEmpty then s"  $description" else ""
            s"    $tagPrefix$tagPadding$paddedName$suffix"
          }
          Seq(s"  ${cat}:") ++ taskNames
        }
        s"${ModuleColors.colorize(groupId, value.noColor)}:\n${categoryLines.mkString("\n")}"
      }
      val legend = FeatureTag.values.map(ft => s"${ft.emoji} = ${ft.description}").mkString("  |  ")
      modulesWithTasks.mkString("\n") + "\n\n  " + legend

  given DotWritable[TasksOutput] with
    def write(value: TasksOutput): String =
      GraphUtils.generateDOT(value.graph, v => v.id, v => Map("label" -> v.id))

  given MermaidWritable[TasksOutput] with
    def write(value: TasksOutput): String =
      GraphUtils.generateMermaidWithSubgraphs(
        value.graph, value.groups,
        v => v.id, v => v.task.name
      )

private[cli] case class PluginsOutput(plugins: Seq[LoadedPluginInfo])
private[cli] object PluginsOutput:
  given JsonRW[PluginsOutput] =
    JsonRW[Map[String, LoadedPluginInfo]].bimap[PluginsOutput](_ => throw UnsupportedOperationException("PluginsOutput is write-only"))(_.plugins.map(p => p.id -> p).toMap)

  given PlainTextWritable[PluginsOutput] with
    def write(value: PluginsOutput): String =
      if value.plugins.isEmpty then "No plugins configured."
      else value.plugins.map { p =>
        val taskStr =
          if p.taskNames.nonEmpty then s" (${p.taskNames.sorted.mkString(", ")})"
          else ""
        val errorStr = p.error.fold("") { err =>
          val lines = err.split('\n')
          val truncated = if lines.length <= 3 then err else lines.take(3).mkString("\n") + "\n..."
          s" (error: $truncated)"
        }
        s"${p.id}$taskStr$errorStr"
      }.mkString("\n")

private case class PlanOutput(
    stages: Seq[(Int, Seq[String])],
    graph: Graph[TaskInstance, DefaultEdge],
    groups: Map[String, Seq[TaskInstance]],
    stageIdxByTask: Map[TaskInstance, Int]
)
private object PlanOutput:
  given JsonRW[PlanOutput] =
    JsonRW[Seq[Seq[String]]].bimap[PlanOutput](_ => throw UnsupportedOperationException("PlanOutput is write-only"))(_.stages.map(_._2))

  given PlainTextWritable[PlanOutput] with
    def write(value: PlanOutput): String =
      value.stages
        .map { case (idx, taskIds) =>
          s"Level #${idx}:\n" + taskIds.map(s => s"  $s").mkString("\n")
        }
        .mkString("\n")

  given DotWritable[PlanOutput] with
    def write(value: PlanOutput): String =
      GraphUtils.generateDOT(value.graph, v => v.id, v => Map("label" -> v.id))

  given MermaidWritable[PlanOutput] with
    def write(value: PlanOutput): String =
      val stageClassDefs = value.stageIdxByTask.values.toSet.toSeq.sorted.map { stageIdx =>
        s"stage$stageIdx" -> CliClientMessageHandler.planMermaidStagePalette(
          stageIdx % CliClientMessageHandler.planMermaidStagePalette.length
        )
      }.toMap
      GraphUtils.generateMermaidWithSubgraphs(
        value.graph, value.groups,
        v => v.id, v => s"${v.task.name} (#${value.stageIdxByTask(v)})",
        extraLines = Seq("%% #N = level: a task only depends on tasks in lower levels, and starts as soon as those are done"),
        vertexCssClassProvider = v => Some(s"stage${value.stageIdxByTask(v)}"),
        classDefs = stageClassDefs
      )
