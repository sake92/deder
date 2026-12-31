package ba.sake.deder.deps

import dependency.{Module, ScalaVersion}
import ba.sake.deder.config.DederProject.{DederModule, JavaModule, ScalaJsModule, ScalaModule, ScalaNativeModule}

/** The library that a module is published as. */
object ModuleLibrary {

  /** The published artifact id, with the platform and Scala version suffixes. */
  def artifactId(module: JavaModule, baseArtifactId: String): String =
    module match {
      case m: ScalaJsModule =>
        s"${baseArtifactId}_sjs${ScalaVersion.jsBinary(m.scalaJsVersion).get}_${ScalaVersion.binary(m.scalaVersion)}"
      case m: ScalaNativeModule =>
        s"${baseArtifactId}_native${ScalaVersion.nativeBinary(m.scalaNativeVersion).get}_${ScalaVersion.binary(m.scalaVersion)}"
      case m: ScalaModule => s"${baseArtifactId}_${ScalaVersion.binary(m.scalaVersion)}"
      case _              => baseArtifactId
    }

  /** `org:name` of the module, if it has `pomSettings`. */
  def of(module: DederModule): Option[String] =
    module match {
      case m: JavaModule => Option(m.pomSettings).map(pom => s"${pom.groupId}:${artifactId(m, pom.artifactId)}")
      case _             => None
    }

  /** Leaves out the JARs of `libraries` (`org:name`), also when another library needs them: modules of the build replace
    * them. A dependency with a classifier or type is kept, because a module has only the main artifact.
    */
  def replaceWithModules(dependencies: Seq[Dependency], libraries: Seq[String]): Seq[Dependency] =
    if libraries.isEmpty then dependencies
    else {
      val replaced = libraries.toSet
      val exclusions = libraries.map { library =>
        val Array(org, name) = library.split(":", 2): @unchecked
        Module(org, name)
      }
      dependencies
        .filterNot { d =>
          val isMainArtifact = d.classifier.isEmpty && d.artifactType.forall(_ == "jar")
          isMainArtifact && replaced(s"${d.applied.organization}:${d.applied.name}")
        }
        .map(_.exclude(exclusions*))
    }
}
