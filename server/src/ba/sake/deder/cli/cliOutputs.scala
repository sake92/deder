package ba.sake.deder.cli

import scala.jdk.CollectionConverters.*
import org.jgrapht.Graph
import org.jgrapht.graph.DefaultEdge
import ba.sake.tupson.JsonRW
import ba.sake.deder.tasks.*
import ba.sake.deder.core.*
import ba.sake.deder.config.DederProject.DederModule

// What the commands print, in every output format.

private[cli] case class CliTaskInfo(
    name: String,
    description: String,
    category: String,
    features: Seq[String]
) derives JsonRW

private[cli] case class ModulesOutput(
    moduleIds: Seq[String],
    graph: Graph[DederModule, DefaultEdge],
    noColor: Boolean
)
private[cli] object ModulesOutput:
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

private[cli] case class TasksOutput(
    taskInfosPerModule: Map[String, Seq[CliTaskInfo]],
    graph: Graph[TaskInstance, DefaultEdge],
    groups: Map[String, Seq[TaskInstance]],
    noColor: Boolean
)
private[cli] object TasksOutput:
  given JsonRW[TasksOutput] =
    JsonRW[Map[String, Seq[CliTaskInfo]]].bimap[TasksOutput](_ => throw UnsupportedOperationException("TasksOutput is write-only"))(_.taskInfosPerModule)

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

private[cli] case class PlanOutput(
    stages: Seq[(Int, Seq[String])],
    graph: Graph[TaskInstance, DefaultEdge],
    groups: Map[String, Seq[TaskInstance]],
    stageIdxByTask: Map[TaskInstance, Int]
)
private[cli] object PlanOutput:
  private val stagePalette: Seq[String] = Seq(
    "fill:#e8f0fe,stroke:#1a73e8,color:#0b1f44",
    "fill:#e6f4ea,stroke:#137333,color:#0d2e1a",
    "fill:#fef7e0,stroke:#ea8600,color:#3a2500",
    "fill:#fce8e6,stroke:#c5221f,color:#3a0d0c",
    "fill:#f3e8fd,stroke:#9334e6,color:#2c0b4a",
    "fill:#e8eaed,stroke:#5f6368,color:#202124"
  )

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
        s"stage$stageIdx" -> stagePalette(
          stageIdx % stagePalette.length
        )
      }.toMap
      GraphUtils.generateMermaidWithSubgraphs(
        value.graph, value.groups,
        v => v.id, v => s"${v.task.name} (#${value.stageIdxByTask(v)})",
        extraLines = Seq("%% #N = level: a task only depends on tasks in lower levels, and starts as soon as those are done"),
        vertexCssClassProvider = v => Some(s"stage${value.stageIdxByTask(v)}"),
        classDefs = stageClassDefs
      )
