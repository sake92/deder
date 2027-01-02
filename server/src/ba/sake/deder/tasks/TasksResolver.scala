package ba.sake.deder.tasks

import scala.jdk.CollectionConverters.*
import org.jgrapht.graph.*
import ba.sake.deder.core.*
import ba.sake.deder.config.DederProject
import ba.sake.deder.config.DederProject.DederModule

class TasksResolver(
    projectConfig: DederProject,
    tasksRegistry: TasksRegistry,
    taskLocks: TaskLockRegistry = TaskLockRegistry()
) {

  val allModules: Seq[DederModule] = projectConfig.modules.asScala.sortBy(_.id).toSeq

  val modulesMap: Map[String, DederModule] =
    allModules.map(m => m.id -> m).toMap

  {
    val missing = for
      module <- allModules
      moduleDep <- module.moduleDeps.asScala
      if !modulesMap.contains(moduleDep.id)
    yield s"Module '${module.id}' depends on module '${moduleDep.id}', which is not in `modules` in deder.pkl"
    if missing.nonEmpty then throw DederException(missing.distinct.mkString("\n"))
  }

  lazy val modulesGraph: SimpleDirectedGraph[DederModule, DefaultEdge] = {
    val graph = new SimpleDirectedGraph[DederModule, DefaultEdge](classOf[DefaultEdge])
    allModules.foreach(graph.addVertex)
    allModules.foreach { m =>
      m.moduleDeps.asScala.foreach { moduleDep =>
        graph.addEdge(m, moduleDep)
      }
    }
    GraphUtils.checkNoCycles(graph, _.id)
    graph
  }

  lazy val taskInstancesPerModule: Map[String, Seq[TaskInstance]] = {
    // make Tasks graph
    allModules.map { module =>
      val taskInstances = tasksRegistry.resolve(module.`type`)
        .filter(t => t.enabled.isDefinedAt(module) && t.enabled(module))
        .map(t => new TaskInstance(module, t, taskLocks.forId(s"${module.id}.${t.name}")))
      module.id -> taskInstances
    }.toMap
  }

  lazy val taskInstancesGraph: SimpleDirectedGraph[TaskInstance, DefaultEdge] = {
    val graph = new SimpleDirectedGraph[TaskInstance, DefaultEdge](classOf[DefaultEdge])
    for module <- allModules do {
      val taskInstances = taskInstancesPerModule(module.id)
      val tasksMap = taskInstances.map(t => t.id -> t).toMap
      taskInstances.foreach { taskInstance =>
        graph.addVertex(taskInstance)
        taskInstance.task.taskDeps.toList.asInstanceOf[List[Task[?, ?, ?]]].foreach { taskDep =>
          val taskDepId = s"${module.id}.${taskDep.name}"
          val taskDepInstance = tasksMap.getOrElse(
            taskDepId,
            throw DederException(s"Task referenced by '${taskInstance.id}' not found: '${taskDepId}'")
          )
          graph.addEdge(taskInstance, taskDepInstance)
        }
        // Dynamic deps (e.g. FanInTask aggregating by kind):
        val siblingTasks = taskInstances.map(_.task)
        taskInstance.task.dynamicDeps(siblingTasks, module.`type`).foreach { dynDep =>
          val depId = s"${module.id}.${dynDep.name}"
          tasksMap.get(depId).foreach { depInstance =>
            graph.addVertex(depInstance) // add if not already a vertex
            graph.addEdge(taskInstance, depInstance)
          }
        }
        taskInstance.task.otherModulesDeps(module).foreach { (otherModule, otherTask) =>
          val depInstance = taskInstancesPerModule
            .getOrElse(otherModule.id, Seq.empty)
            .find(_.task.name == otherTask.name)
            .getOrElse(
              throw DederException(
                s"Module '${module.id}' uses module '${otherModule.id}', which is not in `modules` or has no '${otherTask.name}' task"
              )
            )
          graph.addVertex(depInstance) // add if not already
          graph.addEdge(taskInstance, depInstance)
        }
        // if this task triggers a task in depending module, e.g. compile->compile
        if taskInstance.task.transitive then
          module.moduleDeps.asScala.foreach { moduleDep =>
            taskInstancesPerModule(moduleDep.id).find(_.task.name == taskInstance.task.name).foreach { moduleDepTask =>
              graph.addVertex(moduleDepTask) // add if not already
              graph.addEdge(taskInstance, moduleDepTask)
            }
          }
      }
    }
    GraphUtils.checkNoCycles(graph, _.id)
    graph
  }

  lazy val publicTaskInstancesPerModule: Map[String, Seq[TaskInstance]] =
    taskInstancesPerModule.map { case (moduleId, tasks) =>
      moduleId -> tasks.filter(!_.task.internal)
    }

  lazy val publicTaskInstancesGraph: SimpleDirectedGraph[TaskInstance, DefaultEdge] =
    GraphUtils.projectPublic(taskInstancesGraph, !_.task.internal)

}
