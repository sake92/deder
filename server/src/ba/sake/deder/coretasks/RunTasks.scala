package ba.sake.deder.coretasks

import java.io.File
import scala.jdk.CollectionConverters.*
import com.typesafe.scalalogging.StrictLogging
import ba.sake.deder.tasks.*
import ba.sake.deder.core.*
import ba.sake.deder.config.DederProject.{
  CompileOrder => ConfigCompileOrder,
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
import ba.sake.deder.config.DederProject
import ba.sake.deder.deps.{Dependency, DependencyJars}
import ba.sake.deder.deps.{DepTree, given}

class RunTasks(coreTasks: CoreTasks) extends StrictLogging {
  import coreTasks.*

  val runTask = TaskBuilder
    .make[Seq[String]](
      name = "run",
      singleton = true,
      category = "Run"
    )
    .withDescription("Run the module's configured or discovered main class")
    .dependsOn(runClasspathTask)
    .dependsOn(mainClassesTask)
    .dependsOn(finalMainClassTask)
    .dependsOn(jvmOptionsTask)
    .dependsOn(javaHomeTask)
    .build { ctx =>
      val (runClasspath, discoveredMainClasses, finalMainClass, jvmOptions, javaHome) = ctx.depResults
      finalMainClass match {
        case Some(mc) =>
          val argfile = Argfile.write(ctx.out, "run", jvmOptions, Classpath(runClasspath), mainClass = mc)
          val cmd = Seq(JvmUtils.javaBinary(javaHome), s"@${argfile}") ++ RunTasks.appArgs(ctx.args)
          logger.debug(s"Client should run command: ${cmd}")
          val forkEnv = ctx.module match {
            case m: JavaModule => m.forkEnv.asScala.to(Map)
            case _             => Map.empty
          }
          ctx.notifications.add(ServerNotification.RunSubprocess(cmd, forkEnv, ctx.watch))
          cmd
        case None =>
          if discoveredMainClasses.length > 1 then
            throw DederException(
              s"Multiple main classes discovered for module '${ctx.module.id}': ${discoveredMainClasses.mkString(", ")}. " +
                "Please specify which one to run in deder.pkl or use runMain task with main class argument."
            )
          else throw DederException(s"No main class specified for module: ${ctx.module.id}")
      }
    }

  val runMainTask = TaskBuilder
    .make[Seq[String]](
      name = "runMain",
      singleton = true,
      category = "Run"
    )
    .withDescription("Run a selected main class from the module")
    .dependsOn(runClasspathTask)
    .dependsOn(mainClassesTask)
    .dependsOn(jvmOptionsTask)
    .dependsOn(javaHomeTask)
    .build { ctx =>
      val (runClasspath, discoveredMainClasses, jvmOptions, javaHome) = ctx.depResults
      val selectedMainClass = ctx.args.headOption.getOrElse(
        throw DederException(
          "No main class specified to run. Please provide the main class as an argument. " +
            s"Possible candidates: ${discoveredMainClasses.mkString(", ")}"
        )
      )
      val finalMainClass = discoveredMainClasses.find(_ == selectedMainClass)
      finalMainClass match {
        case Some(mc) =>
          val argfile = Argfile.write(ctx.out, "run", jvmOptions, Classpath(runClasspath), mainClass = mc)
          val cmd = Seq(JvmUtils.javaBinary(javaHome), s"@${argfile}") ++ RunTasks.appArgs(ctx.args.tail)
          logger.debug(s"Client should run command: ${cmd}")
          val forkEnv = ctx.module match {
            case m: JavaModule => m.forkEnv.asScala.to(Map)
            case _             => Map.empty
          }
          ctx.notifications.add(ServerNotification.RunSubprocess(cmd, forkEnv, ctx.watch))
          cmd
        case None =>
          throw DederException(
            s"Class '${selectedMainClass}' with main method not found for module '${ctx.module.id}'. " +
              s"Possible candidates: ${discoveredMainClasses.mkString(", ")}"
          )
      }
    }

  val runMvnAppTask = TaskBuilder
    .make[Seq[String]](
      name = "runMvnApp",
      category = "Run"
    )
    .withDescription("Run a configured Maven-style application tool")
    .dependsOn(sourcesTask)
    .dependsOn(scalaVersionTask)
    .dependsOn(jvmOptionsTask)
    .dependsOn(javaHomeTask)
    .build { ctx =>
      val (sources, scalaVersion, jvmOptions, javaHome) = ctx.depResults
      val sourcePaths = sources.map(_.absPath).filter(os.exists(_)).map(_.toString)

      val userMvnAppsMap: Map[String, DederProject.MvnApp] = ctx.module match {
        case m: JavaModule => m.mvnApps.asScala.toMap
        case _             => Map.empty
      }
      val autoMvnAppsMap: Map[String, DederProject.MvnApp] = ctx.module match {
        case m: ScalaModule =>
          val scalafmtDeps = List("org.scalameta:scalafmt-cli_2.13:3.11.5")
          val scalafmtMain = "org.scalafmt.cli.Cli"
          Map(
            "fmt" -> DederProject.MvnApp(scalafmtDeps.asJava, scalafmtMain, sourcePaths.asJava),
            "fmtCheck" -> DederProject.MvnApp(scalafmtDeps.asJava, scalafmtMain, (Seq("--check") ++ sourcePaths).asJava)
          )
        case _ => Map.empty
      }
      // User-defined apps win over the auto-provided ones (e.g. a custom `fmt`).
      val effectiveMap = (autoMvnAppsMap ++ userMvnAppsMap).map { case (name, app) =>
        name -> (app.deps.asScala.toSeq, app.mainClass, app.args.asScala.toSeq)
      }

      val mvnAppName = ctx.args.headOption.getOrElse(
        throw DederException(
          s"No maven app name specified. Available maven apps: ${effectiveMap.keys.mkString(", ")}"
        )
      )
      effectiveMap.get(mvnAppName) match {
        case Some((deps, mainClass, args)) =>
          val dependencies = deps.map(Dependency.make(_, scalaVersion))
          logger.info(
            s"Resolving dependencies for maven app '${mvnAppName}': ${dependencies.map(_.toString).mkString(", ")}"
          )
          val jars = ctx.dependencyResolver.fetchFiles(dependencies, Some(ctx.notifications))
          logger.info(s"Resolved jars for maven app '${mvnAppName}': ${jars.map(_.toString).mkString(", ")}")
          val argfile = Argfile.write(ctx.out, mvnAppName, jvmOptions, Classpath(jars), mainClass = mainClass, args = args)
          val cmd = Seq(JvmUtils.javaBinary(javaHome), s"@${argfile}") ++ RunTasks.appArgs(ctx.args.tail)
          logger.info(s"Running maven app '${mvnAppName}': ${cmd}")
          val forkEnv = ctx.module match {
            case m: JavaModule => m.forkEnv.asScala.to(Map)
            case _             => Map.empty
          }
          ctx.notifications.add(ServerNotification.RunSubprocess(cmd, forkEnv, false))
          cmd
        case _ =>
          throw DederException(
            s"Maven app '${mvnAppName}' not found for module '${ctx.module.id}'. " +
              s"Available maven apps: ${effectiveMap.keys.mkString(", ")}"
          )
      }
    }

  val replDepsTask = CachedTaskBuilder
    .make[Seq[Dependency]](
      name = "replDeps",
      category = "REPL"
    )
    .withDescription("Dependencies needed by the module REPL")
    .withCacheVersion(1) // added scala3-library
    .dependsOn(scalaVersionTask)
    .build { ctx =>
      val scalaVersion = ctx.depResults._1
      ctx.module match {
        case _: ScalaModule =>
          if scalaVersion.startsWith("3.") then
            if RunTasks.hasSeparateRepl(scalaVersion) then
              Seq(
                Dependency.make(s"org.scala-lang::scala3-repl:${scalaVersion}", scalaVersion),
                // since 3.9 scala3-repl excludes the Scala library
                Dependency.make(s"org.scala-lang::scala3-library:${scalaVersion}", scalaVersion)
              )
            else Seq(Dependency.make(s"org.scala-lang::scala3-compiler:${scalaVersion}", scalaVersion))
          else
            Seq(
              Dependency.make(s"org.scala-lang:scala-compiler:${scalaVersion}", scalaVersion),
              Dependency.make(s"org.scala-lang:scala-reflect:${scalaVersion}", scalaVersion)
            )
        case _ => Seq.empty
      }
    }

  // Uncached, like dependencyJars: a cached result would keep the hash of the JARs it first resolved.
  val replJarsTask = TaskBuilder
    .make[DependencyJars](
      name = "replJars",
      category = "REPL"
    )
    .withDescription("Resolved REPL classpath JARs")
    .dependsOn(replDepsTask)
    .build { ctx =>
      val replDeps = ctx.depResults._1
      DependencyJars(if replDeps.isEmpty then Seq.empty else ctx.dependencyResolver.fetchFiles(replDeps))
    }

  val replTask = TaskBuilder
    .make[Seq[String]](
      name = "repl",
      singleton = true,
      supportedModuleTypes = Set(
        ModuleType.JAVA,
        ModuleType.JAVA_TEST,
        ModuleType.SCALA,
        ModuleType.SCALA_TEST
      ),
      category = "REPL"
    )
    .withDescription("Start a Scala REPL or JShell for the module")
    .dependsOn(runClasspathTask)
    .dependsOn(scalaVersionTask)
    .dependsOn(jvmOptionsTask)
    .dependsOn(javaHomeTask)
    .dependsOn(replJarsTask)
    .build { ctx =>
      val (runClasspath, scalaVersion, jvmOptions, javaHome, replJars) = ctx.depResults
      val forkEnv = ctx.module match {
        case m: JavaModule => m.forkEnv.asScala.to(Map)
        case _             => Map.empty
      }
      val cmd = ctx.module match {
        case _: ScalaModule =>
          // on startup the Scala 2 REPL binds `$intp`, and since 3.8 the Scala 3 one imports pprint:
          // their classes must be on this classpath too
          val startupJars =
            if scalaVersion.startsWith("2.") || RunTasks.hasSeparateRepl(scalaVersion) then replJars.files else Seq.empty
          val userClasspath = (runClasspath ++ startupJars).distinct.map(_.toString).mkString(File.pathSeparator)
          val mainClass =
            if scalaVersion.startsWith("3.") then "dotty.tools.repl.Main"
            else "scala.tools.nsc.MainGenericRunner"
          val argfile = Argfile.write(ctx.out, "repl", jvmOptions, Classpath(replJars.files),
            mainClass = mainClass, args = Seq("-classpath", userClasspath))
          Seq(JvmUtils.javaBinary(javaHome), s"@${argfile}") ++ ctx.args
        case _ =>
          val jshellBin = JvmUtils.jshellBinary(javaHome)
          val userClasspath = runClasspath.map(_.toString).mkString(File.pathSeparator)
          Seq(jshellBin, "--class-path", userClasspath) ++ ctx.args
      }
      logger.debug(s"Client should run command: ${cmd}")
      ctx.notifications.add(ServerNotification.RunSubprocess(cmd, forkEnv, false))
      cmd
    }

  // order matters for dependency resolution!!
  val all: Seq[Task[?, ?, ?]] = Seq(
    runTask,
    runMainTask,
    runMvnAppTask,
    replDepsTask,
    replJarsTask,
    replTask
  )
}

object RunTasks {

  /** scala3-repl is a separate artifact only from 3.8+; older 3.x include the REPL in scala3-compiler. */
  private def hasSeparateRepl(scalaVersion: String): Boolean =
    scalaVersion.startsWith("3.") && scalaVersion.split("\\.").lift(1).flatMap(_.toIntOption).exists(_ >= 8)

  /** Arguments for the app: the first `--` is a separator and dropped (`Main -- --port 8080` gives `--port 8080`),
    * like for test tasks. A further `--` is passed to the app as is.
    */
  def appArgs(args: Seq[String]): Seq[String] = {
    val (before, after) = args.span(_ != "--")
    before ++ after.drop(1)
  }
}
