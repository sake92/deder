package ba.sake.deder.tasks

import ba.sake.deder.core.*
import ba.sake.deder.deps.Dependency

object PlainTextInstances:
  given PlainTextWritable[Dependency] with
    def write(dep: Dependency): String =
      s"${dep.coursierDep.module.organization}:${dep.coursierDep.module.name}:${dep.coursierDep.version}"
