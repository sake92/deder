package ba.sake.deder

import ba.sake.deder.config.DederProject
import ba.sake.deder.deps.DependencyResolver

/** A successfully loaded project. */
case class DederProjectStateData(
    projectConfig: DederProject,
    tasksRegistry: TasksRegistry,
    tasksResolver: TasksResolver,
    executionPlanner: ExecutionPlanner,
    dependencyResolver: DependencyResolver
)
