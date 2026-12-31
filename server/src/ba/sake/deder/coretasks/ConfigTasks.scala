package ba.sake.deder.coretasks

import scala.jdk.CollectionConverters.*
import ba.sake.tupson.JsonRW
import ba.sake.deder.tasks.*
import ba.sake.deder.core.{*, given}
import ba.sake.deder.compilation.{MultiRelease, MultiReleaseVersion}
import ba.sake.deder.config.DederProject.{
  JavaModule,
  JavaTestModule,
  ModuleType,
  ScalaJsModule,
  ScalaJsTestModule,
  ScalaModule,
  ScalaNativeModule,
  ScalaNativeTestModule,
  ScalaTestModule
}
import ba.sake.deder.deps.{Boms, ForcedVersions, ModuleLibrary, PlatformDependencies}

/** The tasks of [[CoreTasks]] that only read a value from the project config.
  *
  * They are the config inputs of cached tasks. A CachedTask's key only covers its dependencies' outputs, so every config
  * value a cached task reads must come through a dependency like these.
  *
  * Static task deps must exist on every module, so tasks for some platforms are defined for all modules too (None if not
  * applicable).
  */
trait ConfigTasks {

  val multiReleaseVersionsTask = ConfigValueTask[Seq[MultiReleaseVersion]](
    name = "multiReleaseVersions",
    execute = ctx => MultiRelease.versions(ctx.module),
    internal = true
  )

  val javaHomeTask = ConfigValueTask[Option[os.Path]](
    name = "javaHome",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule => Option(m.javaHome).map(ModulePaths.absolute(m, "javaHome", _))
        case _             => None
      }
    },
    description = "Configured JDK home for compilation and execution",
    category = "Configuration"
  )(using summon[JsonRW[Option[os.Path]]], JvmUtils.javaHomeHashable)

  val javaVersionTask = ConfigValueTask[Option[String]](
    name = "javaVersion",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule => Option(m.javaVersion)
        case _             => None
      }
    },
    description = "Configured Java release target",
    category = "Configuration"
  )

  protected val compileOrderTask = ConfigValueTask[String](
    name = "compileOrder",
    internal = true,
    execute = ctx => ctx.module.asInstanceOf[JavaModule].compileOrder.name()
  )

  val javacOptionsTask = ConfigValueTask[Seq[String]](
    name = "javacOptions",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule => m.javacOptions.asScala.toSeq
        case _             => Seq.empty
      }
    },
    description = "Java compiler options",
    category = "Configuration"
  )

  val scalacOptionsTask = ConfigValueTask[Seq[String]](
    name = "scalacOptions",
    execute = { ctx =>
      ctx.module match {
        case m: ScalaModule => m.scalacOptions.asScala.toSeq
        case _              => Seq.empty
      }
    },
    description = "Scala compiler options",
    category = "Configuration"
  )

  val scalaVersionTask = ConfigValueTask[String](
    name = "scalaVersion",
    execute = { ctx =>
      ctx.module match {
        case m: ScalaModule => m.scalaVersion
        case _              => "2.13.17" // dummy default scala version
      }
    },
    description = "Scala version used by the module",
    category = "Configuration"
  )

  // Static task deps must exist on every module, so these are defined for all modules (None if not applicable).
  val scalaJsVersionTask = ConfigValueTask[Option[String]](
    name = "scalaJsVersion",
    execute = { ctx =>
      ctx.module match {
        case m: ScalaJsModule => Some(m.scalaJsVersion)
        case _                => None
      }
    },
    internal = true
  )

  val scalaNativeVersionTask = ConfigValueTask[Option[String]](
    name = "scalaNativeVersion",
    execute = { ctx =>
      ctx.module match {
        case m: ScalaNativeModule => Some(m.scalaNativeVersion)
        case _                    => None
      }
    },
    internal = true
  )

  protected val configuredScalaSemanticdbVersionTask = ConfigValueTask[Option[String]](
    name = "configuredScalaSemanticdbVersion",
    execute = { ctx =>
      ctx.module match {
        case m: ScalaModule => Option(m.scalaSemanticdbVersion)
        case _              => None
      }
    },
    internal = true
  )

  protected val testFrameworksTask = ConfigValueTask[Seq[String]](
    name = "testFrameworks",
    execute = { ctx =>
      ctx.module match {
        case m: JavaTestModule        => m.testFrameworks.asScala.toSeq
        case m: ScalaTestModule       => m.testFrameworks.asScala.toSeq
        case m: ScalaJsTestModule     => m.testFrameworks.asScala.toSeq
        case m: ScalaNativeTestModule => m.testFrameworks.asScala.toSeq
        case _                        => Seq.empty
      }
    },
    supportedModuleTypes = Set(
      ModuleType.JAVA_TEST,
      ModuleType.SCALA_TEST,
      ModuleType.SCALA_JS_TEST,
      ModuleType.SCALA_NATIVE_TEST
    ),
    internal = true
  )

  val depsTask = ConfigValueTask[Seq[String]](
    name = "deps",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule => m.deps.asScala.toSeq
        case _             => Seq.empty
      }
    },
    description = "Declared module dependencies",
    category = "Dependencies"
  )

  val bomDepsTask = ConfigValueTask[Seq[String]](
    name = "bomDeps",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule => m.bomDeps.asScala.toSeq
        case _             => Seq.empty
      }
    },
    description = "BOMs that provide the versions of dependencies",
    category = "Dependencies"
  )

  /** `org:name:version` of the module's BOMs. */
  val bomsTask = ConfigValueTask[Seq[String]](
    name = "boms",
    execute = { ctx =>
      ctx.module match {
        case m: ScalaModule => Boms.coordinates(m.bomDeps.asScala.toSeq, m.scalaVersion)
        case m: JavaModule  => Boms.coordinates(m.bomDeps.asScala.toSeq, "2.13.17") // Java modules can't use `::`
        case _              => Seq.empty
      }
    },
    internal = true
  )

  /** `org:name` that the module is published as. */
  val moduleLibraryTask = ConfigValueTask[Option[String]](
    name = "moduleLibrary",
    execute = { ctx => ModuleLibrary.of(ctx.module) },
    internal = true
  )

  val forcedVersionsTask = ConfigValueTask[Seq[String]](
    name = "forcedVersions",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule => m.forcedVersions.asScala.toSeq
        case _             => Seq.empty
      }
    },
    description = "Library versions that win over all others",
    category = "Dependencies"
  )

  /** `org:name:version` of the module's forced versions. */
  val forcedCoordinatesTask = ConfigValueTask[Seq[String]](
    name = "forcedCoordinates",
    execute = { ctx =>
      def coordinates(m: JavaModule, scalaVersion: String, platform: Option[String] = None) =
        ForcedVersions.coordinates(m.forcedVersions.asScala.toSeq, scalaVersion, platform)
      ctx.module match {
        case m: ScalaJsModule => coordinates(m, m.scalaVersion, PlatformDependencies.artifactSuffix(Some(m.scalaJsVersion), None))
        case m: ScalaNativeModule =>
          coordinates(m, m.scalaVersion, PlatformDependencies.artifactSuffix(None, Some(m.scalaNativeVersion)))
        case m: ScalaModule => coordinates(m, m.scalaVersion)
        case m: JavaModule  => coordinates(m, "2.13.17") // Java modules can't use `::`
        case _              => Seq.empty
      }
    },
    internal = true
  )

  // project-level configured Maven repositories
  val repositoriesTask = ConfigValueTask[Seq[String]](
    name = "repositories",
    execute = { ctx =>
      val userRepos = ctx.project.repositories.asScala.map(_.url).toSeq
      val includeDefaults = ctx.project.includeDefaultRepos
      val repoList = Seq.newBuilder[String]
      repoList ++= userRepos
      if includeDefaults then
        if userRepos.nonEmpty then repoList += "Maven Central + Ivy2 local (defaults)"
        else repoList += "Maven Central + Ivy2 local (defaults, no custom repos configured)"
      repoList.result()
    },
    description = "Effective Maven and Ivy repositories",
    category = "Dependencies"
  )

  // compile-only deps: used for compilation, excluded from runtime classpath
  val compileOnlyDepsTask = ConfigValueTask[Seq[String]](
    name = "compileOnlyDeps",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule => m.compileOnlyDeps.asScala.toSeq
        case _             => Seq.empty
      }
    },
    description = "Compile-only dependency declarations",
    category = "Dependencies"
  )

  val javaSemanticdbVersionTask = ConfigValueTask[String](
    name = "javaSemanticdbVersion",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule => m.javaSemanticdbVersion
        case _             => "0.11.1"
      }
    },
    description = "semanticdb-javac version",
    category = "Configuration"
  )

  val semanticdbEnabledTask = ConfigValueTask[Boolean](
    name = "semanticdbEnabled",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule => m.semanticdbEnabled
        case _             => false
      }
    },
    description = "Whether SemanticDB generation is enabled",
    category = "Configuration"
  )

  val javacAnnotationProcessorDepsTask = ConfigValueTask[Seq[String]](
    name = "javacAnnotationProcessorDeps",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule => m.javacAnnotationProcessorDeps.asScala.toSeq
        case _             => Seq.empty
      }
    },
    description = "Java annotation-processor declarations",
    category = "Dependencies"
  )

  val scalacPluginDepsTask = ConfigValueTask[Seq[String]](
    name = "scalacPluginDeps",
    execute = { ctx =>
      ctx.module match {
        case m: ScalaModule => m.scalacPluginDeps.asScala.toSeq
        case _              => Seq.empty
      }
    },
    description = "Scala compiler-plugin declarations",
    category = "Dependencies"
  )

  val jvmOptionsTask = ConfigValueTask[Seq[String]](
    name = "jvmOptions",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule => m.jvmOptions.asScala.toSeq
        case _             => Seq.empty
      }
    },
    description = "JVM options used for run and test processes",
    category = "Configuration"
  )

  val mainClassTask = ConfigValueTask[Option[String]](
    name = "mainClass",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule => Option(m.mainClass)
        case _             => None
      }
    },
    description = "Configured main class",
    category = "Run"
  )
}
