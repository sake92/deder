package ba.sake.deder.publish

import scala.jdk.CollectionConverters.*
import ba.sake.tupson.JsonRW
import ba.sake.deder.coretasks.*
import ba.sake.deder.tasks.*
import ba.sake.deder.publish.{Hasher, PgpSigner, PomGenerator, PomSettings, Publisher}
import ba.sake.deder.config.DederProject.*
import ba.sake.deder.config.DederCredentials.*
import ba.sake.deder.config.CredentialsParser
import ba.sake.deder.core.{*, given}
import ba.sake.deder.jvm.*
import ba.sake.deder.compilation.MultiRelease
import dependency.ScalaVersion
import ba.sake.deder.deps.{Dependency, DependencyJars, ForcedVersions}
import ba.sake.deder.zinc.JavacOptions
import java.io.File
import javax.tools.ToolProvider
import com.typesafe.scalalogging.StrictLogging

class PublishTasks(coreTasks: CoreTasks) extends StrictLogging {

  private def detectGitVersion(): String =
    val snapshot = GitSemVer.snapshotRequested(RequestContext.current.get().envVars, sys.env)
    GitSemVer.detectVersion(DederGlobals.projectRootDir, snapshot)

  val versionTask = TaskBuilder
    .make[String](name = "version", category = "Publishing")
    .withDescription("Resolve the module version from POM settings or Git tags")
    .build { ctx =>
      ctx.module match {
        case jm: JavaModule =>
          val pom = jm.pomSettings
          if pom != null && pom.version != null then pom.version
          else detectGitVersion()
        case _ => detectGitVersion()
      }
    }

  val manifestSettingsTask = ConfigValueTask[ManifestEntries](
    name = "manifest",
    execute = { ctx =>
      ctx.module match {
        case m: JavaModule =>
          ManifestEntries(
            mainAttributes = m.manifest.mainAttributes.asScala.toMap,
            groups = m.manifest.groups.asScala.view.mapValues(_.asScala.toMap).toMap
          )
        case _ => ManifestEntries.Empty
      }
    },
    description = "JAR manifest entries from module configuration"
  )

  val pomSettingsTask = ConfigValueTask[Option[PomSettings]](
    name = "pomSettings",
    execute = { ctx =>
      ctx.module match {
        case jm: JavaModule =>
          val pom = jm.pomSettings
          if jm.publish && pom == null then
            throw RuntimeException(s"POM settings are not set for ${jm.id}, but publish is enabled")
          Option(pom).map { pom =>
            val finalArtifactId = jm match {
              case m: ScalaJsModule =>
                s"${pom.artifactId}_sjs${ScalaVersion.jsBinary(m.scalaJsVersion).get}_${ScalaVersion.binary(m.scalaVersion)}"
              case m: ScalaNativeModule =>
                s"${pom.artifactId}_native${ScalaVersion.nativeBinary(m.scalaNativeVersion).get}_${ScalaVersion.binary(m.scalaVersion)}"
              case m: ScalaModule =>
                s"${pom.artifactId}_${ScalaVersion.binary(m.scalaVersion)}"
              case _ =>
                pom.artifactId
            }
            val resolvedVersion =
              if pom.version != null then pom.version
              else detectGitVersion()
            PomSettings(
              groupId = pom.groupId,
              artifactId = finalArtifactId,
              version = resolvedVersion
            )
          }
        case other => throw RuntimeException(s"POM settings cannot be applied to $other")
      }
    },
    description = "Resolved Maven publication coordinates"
  )

  val finalManifestSettingsTask = CachedTaskBuilder
    .make[ManifestEntries](name = "finalManifest", category = "Publishing")
    .withDescription("Merge manifest, main-class, and publication metadata")
    .dependsOn(manifestSettingsTask)
    .dependsOn(coreTasks.finalMainClassTask)
    .dependsOn(pomSettingsTask)
    .dependsOn(versionTask)
    .dependsOn(coreTasks.multiReleaseVersionsTask)
    .build { ctx =>
      val (manifestEntries, mainClass, pomSettings, version, multiReleaseVersions) = ctx.depResults
      import java.util.jar.Attributes.Name as JarName

      // defaults from pom settings (when available)
      val pomDefaults = pomSettings match {
        case Some(pom) =>
          Map(
            JarName.IMPLEMENTATION_VENDOR.toString -> pom.groupId,
            JarName.IMPLEMENTATION_TITLE.toString -> pom.artifactId,
            JarName.IMPLEMENTATION_VERSION.toString -> version
          )
        case None =>
          Map(
            JarName.IMPLEMENTATION_TITLE.toString -> ctx.module.id,
            JarName.IMPLEMENTATION_VERSION.toString -> version
          )
      }

      // main class entry (when available)
      val mainClassEntry = mainClass.map(mc => JarName.MAIN_CLASS.toString -> mc)

      val multiReleaseEntry = Option.when(multiReleaseVersions.nonEmpty)(JarManifest.MultiRelease)

      // precedence: pomDefaults < mainClass < user manifest entries
      val merged = pomDefaults ++ mainClassEntry ++ multiReleaseEntry ++ manifestEntries.mainAttributes
      manifestEntries.copy(mainAttributes = merged)
    }

  val jarTask = CachedTaskBuilder
    .make[DederPath](name = "jar", category = "Publishing")
    .withDescription("Package compiled classes and resources as a JAR")
    .dependsOn(coreTasks.compileTask)
    .dependsOn(coreTasks.resourcesTask)
    .dependsOn(coreTasks.allGeneratedResourcesTask)
    .dependsOn(finalManifestSettingsTask)
    .build { ctx =>
      val (localClasspath, resources, generatedResources, manifestEntries) = ctx.depResults
      val resultJarPath = ctx.out / s"${ctx.module.id}.jar"
      val jarInputPaths =
        Seq(localClasspath.classesDir.absPath, DederGlobals.multiReleaseClassesDir(ctx.module.id)) ++ resources.map(_.absPath) ++ generatedResources.map(_.absPath)
      JarUtils.createJar(
        resultJarPath,
        jarInputPaths,
        manifestEntries.toJarManifest
      )
      DederPath(resultJarPath)
    }

  val allJarsTask = CachedTaskBuilder
    .make[Seq[DederPath]](
      name = "allJars",
      transitive = true,
      category = "Publishing"
    )
    .withDescription("JARs for the module and its transitive module dependencies")
    .dependsOn(jarTask)
    .build { ctx =>
      val jar = ctx.depResults._1
      ctx.transitiveResults.flatten.flatten.prepended(jar).reverse.distinct.reverse
    }

  private val skipAssemblyEntry: String => Boolean = { name =>
    // skip .tasty files (only needed for incremental compilation, not at runtime)
    val isTasty = name.endsWith(".tasty")
    // skip signature files to avoid "invalid signature file" errors when running the assembly jar
    val lower = name.toLowerCase
    val isSignatureFile = lower.endsWith(".sf") || lower.endsWith(".rsa") || lower.endsWith(".dsa")
    val isManifest = lower.endsWith("manifest.mf")
    isTasty || (lower.startsWith("meta-inf/") && (isSignatureFile || isManifest))
  }

  val assemblyDepsTask = CachedTaskBuilder
    .make[os.Path](
      name = "assemblyDeps",
      supportedModuleTypes = Set(ModuleType.JAVA, ModuleType.JAVA_TEST, ModuleType.SCALA, ModuleType.SCALA_TEST),
      category = "Publishing"
    )
    .withDescription("Merge dependency JARs for an assembly")
    .withCacheVersion(1) // keeps Multi-Release of the dependencies
    .dependsOn(coreTasks.dependencyJarsTask)
    .build { ctx =>
      val depsJars = ctx.depResults._1.files
      os.makeDir.all(ctx.out)
      val depsJarPath = ctx.out / "deps.jar"
      JarUtils.mergeJars(depsJarPath, depsJars, JarManifest.Default, skipAssemblyEntry)
      depsJarPath
    }

  // only for watch mode: source files must be inside the project, but the rules file can be anywhere
  private val shadeRulesFileTask = SourceFilesTask(
    name = "shadeRulesFile",
    supportedModuleTypes = Set(ModuleType.JAVA, ModuleType.JAVA_TEST, ModuleType.SCALA, ModuleType.SCALA_TEST),
    internal = true,
    execute = { ctx =>
      val module = ctx.module.asInstanceOf[JavaModule]
      Option(module.shadeRulesFile).toSeq
        .map(ModulePaths.resolve(module, _))
        .filter(_.startsWith(DederGlobals.projectRootDir))
        .map(DederPath(_))
    }
  )

  // Uncached: the result hash covers the contents of the file, so editing it reruns assembly.
  private val shadeRulesTask = TaskBuilder
    .make[Option[os.Path]](
      name = "shadeRules",
      supportedModuleTypes = Set(ModuleType.JAVA, ModuleType.JAVA_TEST, ModuleType.SCALA, ModuleType.SCALA_TEST),
      internal = true
    )
    .dependsOn(shadeRulesFileTask)
    .build { ctx =>
      val module = ctx.module.asInstanceOf[JavaModule]
      Option(module.shadeRulesFile).map { path =>
        val file = ModulePaths.resolve(module, path)
        if !os.isFile(file) then
          throw DederException(s"`shadeRulesFile` of module `${module.id}` not found: ${file}")
        file
      }
    }

  val assemblyTask = CachedTaskBuilder
    .make[DederPath](
      name = "assembly",
      supportedModuleTypes = Set(ModuleType.JAVA, ModuleType.JAVA_TEST, ModuleType.SCALA, ModuleType.SCALA_TEST),
      category = "Publishing"
    )
    .withDescription("Build an executable JAR containing module dependencies")
    .dependsOn(finalManifestSettingsTask)
    .dependsOn(assemblyDepsTask)
    .dependsOn(allJarsTask)
    .dependsOn(shadeRulesTask)
    .build { ctx =>
      val (manifestEntries, assemblyDepsJar, allModulesJars, shadeRulesFile) = ctx.depResults
      val t0 = System.currentTimeMillis()
      os.makeDir.all(ctx.out)
      val mergedJar = ctx.out / "mergedJar.jar"
      JarUtils.mergeJars(
        mergedJar,
        allModulesJars.map(_.absPath) ++ Seq(assemblyDepsJar),
        manifestEntries.toJarManifest,
        skipAssemblyEntry
      )
      val resultJarPath = ctx.out / "out.jar"

      val rules = shadeRulesFile.toSeq.flatMap(JarUtils.parseShadeRules)
      val shadeRulesOpt = Option.when(rules.nonEmpty)(rules)

      shadeRulesOpt match {
        case Some(_) =>
          JarUtils.createAssemblyJar(resultJarPath, mergedJar, shadeRulesOpt)
        case None =>
          // no shading needed, just rename the merged jar
          logger.info(s"assemblyTask: skipping shade (no rules), using merged jar directly")
          os.move.over(mergedJar, resultJarPath)
      }
      logger.info(s"assemblyTask: total elapsed ${System.currentTimeMillis() - t0}ms for module ${ctx.module.id}")
      DederPath(resultJarPath)
    }

  val moduleDepsPomSettingsTask = CachedTaskBuilder
    .make[Seq[Seq[PomSettings]]](
      name = "moduleDepsPomSettings",
      transitive = true,
      category = "Publishing"
    )
    .withDescription("Publication coordinates for direct module dependencies")
    .dependsOn(pomSettingsTask)
    .build { ctx =>
      val pom: Option[PomSettings] = ctx.depResults._1
      // Index 0: this module's own pom settings (0 or 1 item)
      // Index 1: all direct module deps' pom settings combined (each dep contributes its index-0)
      val directDepsPoms = ctx.transitiveResults.headOption
        .getOrElse(Seq.empty)
        .flatMap(_.headOption)
        .flatten
      Seq(pom.toSeq, directDepsPoms)
    }

  private val managedModulesPomSettingsTask: OtherModulesTask[Option[PomSettings]] = OtherModulesTask(
    name = "managedModulesPomSettings",
    modules = {
      case m: BomModule => m.managedModules.asScala.toSeq
      case _            => Seq.empty
    },
    task = pomSettingsTask,
    description = "Publication coordinates of the modules in `managedModules`",
    category = "Publishing",
    internal = true
  )

  // Uncached: it checks settings that are not in its inputs
  private val managedModulesTask = TaskBuilder
    .make[Seq[PomSettings]](
      name = "managedModules",
      category = "Publishing",
      internal = true
    )
    .withDescription("Checked publication coordinates of the modules listed in a BOM")
    .dependsOn(managedModulesPomSettingsTask)
    .build { ctx =>
      ctx.module match {
        case bom: BomModule =>
          if !bom.deps.isEmpty || !bom.moduleDeps.isEmpty then
            throw DederException(
              s"BOM module '${bom.id}' can't have `deps` or `moduleDeps`. " +
                "List modules in `managedModules`, and other libraries in `forcedVersions`."
            )
          val unpublished = bom.managedModules.asScala.toSeq.filterNot(_.publish).map(m => s"'${m.id}'")
          if unpublished.nonEmpty then
            throw DederException(
              s"BOM module '${bom.id}' lists modules that are not published: ${unpublished.mkString(", ")}. " +
                "Set `publish = true` on them, or remove them from `managedModules`."
            )
          ctx.depResults._1.flatten.distinct
        case _ => Seq.empty
      }
    }

  val sourcesJarTask = CachedTaskBuilder
    .make[Option[DederPath]](name = "sourcesJar", category = "Publishing")
    .withDescription("Package module sources as a JAR")
    .dependsOn(pomSettingsTask)
    .dependsOn(coreTasks.sourcesTask)
    .dependsOn(coreTasks.multiReleaseVersionsTask)
    .dependsOn(coreTasks.multiReleaseSourcesTask)
    .build { ctx =>
      val (pomSettingsOpt, sources, multiReleaseVersions, _) = ctx.depResults
      pomSettingsOpt.map { pomSettings =>
        os.makeDir.all(ctx.out)
        val resultJarPath = ctx.out / s"${pomSettings.artifactId}-sources.jar"
        os.remove(resultJarPath)
        // the sources of a multi-release JAR go next to where their classes are in the main JAR
        val versionedSources = multiReleaseVersions.flatMap { version =>
          version
            .sourceDirs(ctx.module)
            .map(dir => os.zip.ZipSource.fromPathTuple(dir.absPath -> MultiRelease.versionDir(version.version)))
        }
        val mainSources = sources.map(_.absPath).filter(os.exists(_)).map(os.zip.ZipSource.fromPath)
        os.zip(resultJarPath, mainSources ++ versionedSources)
        DederPath(resultJarPath)
      }
    }

  val javadocJarTask = CachedTaskBuilder
    .make[Option[DederPath]](name = "javadocJar", category = "Publishing")
    .withDescription("Generate and package API documentation")
    .dependsOn(coreTasks.scalaVersionTask)
    .dependsOn(pomSettingsTask)
    .dependsOn(coreTasks.sourcesTask)
    .dependsOn(coreTasks.compilerDepsTask)
    .dependsOn(coreTasks.compileClasspathTask)
    .dependsOn(coreTasks.compileOnlyJarsTask)
    .dependsOn(coreTasks.scalacOptionsTask)
    .dependsOn(coreTasks.scalacPluginsTask)
    .dependsOn(coreTasks.javacOptionsTask)
    .dependsOn(coreTasks.compileTask)
    .build { ctx =>
      val (
        scalaVersion,
        pomSettingsOpt,
        sources,
        compilerDeps,
        compileClasspath,
        compileOnlyJars,
        scalacOptions,
        scalacPlugins,
        javacOptions,
        _
      ) = ctx.depResults
      // the doc tools resolve the same types the compiler did, so they need the compile-only JARs too
      val docClasspath = (Classpath(compileClasspath) ++ Classpath(compileOnlyJars.files)).entries
      val classesDir = DederPath(DederGlobals.classesDir(ctx.module.id))
      pomSettingsOpt.map { pomSettings =>
        os.remove.all(ctx.out)
        os.makeDir.all(ctx.out)
        val generatedDir = ctx.out / "generated"
        os.makeDir.all(generatedDir)
        val sourceFiles = DocGenerator.filesIn(sources.map(_.absPath), Set("scala", "java"))
        ctx.module match {
          case _: ScalaModule =>
            if scalaVersion.startsWith("3.") then {
              val tastyFiles = DocGenerator.filesIn(Seq(classesDir.absPath), Set("tasty"))
              if tastyFiles.isEmpty then
                throw RuntimeException(s"No .tasty files found in ${classesDir} for generating scaladoc")
              DocGenerator.scaladoc3(
                scalaVersion,
                tastyFiles,
                docClasspath,
                generatedDir,
                extraArgs = Seq.empty,
                ctx.dependencyResolver,
                ctx.notifications
              )
            } else if sourceFiles.nonEmpty then {
              val compilerJars = ctx.dependencyResolver.fetchFiles(compilerDeps, Some(ctx.notifications))
              val options = DocGenerator.scaladoc2Options(scalacOptions, scalacPlugins.files)
              DocGenerator.scaladoc2(compilerJars, sourceFiles, docClasspath, generatedDir, extraArgs = options)
            }
          case _ =>
            // a module without Java sources (only resources, say) gets an empty javadoc JAR
            if sourceFiles.exists(_.ext == "java") then
              DocGenerator.javadoc(sourceFiles, docClasspath, generatedDir, JavacOptions.forJavadoc(javacOptions))
        }

        val resultJarPath = ctx.out / s"${pomSettings.artifactId}-javadoc.jar"
        os.remove(resultJarPath)
        os.zip(resultJarPath, Seq(generatedDir))
        DederPath(resultJarPath)
      }
    }

  // Source dirs of the module and the modules it depends on. DederPath's Hashable hashes their contents, so editing
  // only a doc comment (which changes no Scala 2 bytecode) still reruns docSite.
  private val allSourcesTask = TaskBuilder
    .make[Seq[DederPath]](
      name = "allSources",
      transitive = true,
      category = "Documentation",
      internal = true
    )
    .withDescription("Source folders of the module and of the modules it depends on")
    .dependsOn(coreTasks.sourcesTask)
    .build { ctx =>
      (ctx.depResults._1 ++ ctx.transitiveResults.flatten.flatten).distinct
    }

  // Compile-only JARs of the module and the modules it depends on: the doc tools resolve the same types the compiler did
  private val allCompileOnlyJarsTask = TaskBuilder
    .make[DependencyJars](
      name = "allCompileOnlyJars",
      transitive = true,
      category = "Documentation",
      internal = true
    )
    .withDescription("Compile-only JARs of the module and of the modules it depends on")
    .dependsOn(coreTasks.compileOnlyJarsTask)
    .build { ctx =>
      DependencyJars((ctx.depResults._1.files ++ ctx.transitiveResults.flatten.flatMap(_.files)).distinct)
    }

  // Compiler plugins of the module and the modules it depends on, for Scaladoc 2
  private val allScalacPluginsTask = TaskBuilder
    .make[DependencyJars](
      name = "allScalacPlugins",
      transitive = true,
      category = "Documentation",
      internal = true
    )
    .withDescription("Scala compiler-plugin JARs of the module and of the modules it depends on")
    .dependsOn(coreTasks.scalacPluginsTask)
    .build { ctx =>
      DependencyJars((ctx.depResults._1.files ++ ctx.transitiveResults.flatten.flatMap(_.files)).distinct)
    }

  // scalacOptions of the module and the modules it depends on, for Scaladoc 2, which type-checks all their sources at
  // once. Each module's options are kept whole, an option can take a value, and the same list is added only once.
  private val allScalacOptionsTask = TaskBuilder
    .make[Seq[Seq[String]]](
      name = "allScalacOptions",
      transitive = true,
      category = "Documentation",
      internal = true
    )
    .withDescription("scalacOptions of the module and of the modules it depends on")
    .dependsOn(coreTasks.scalacOptionsTask)
    .build { ctx =>
      (Seq(ctx.depResults._1) ++ ctx.transitiveResults.flatten.flatten).filter(_.nonEmpty).distinct
    }

  // javacOptions of the module and the modules it depends on, for javadoc, which reads all their sources at once
  private val allJavacOptionsTask = TaskBuilder
    .make[Seq[Seq[String]]](
      name = "allJavacOptions",
      transitive = true,
      category = "Documentation",
      internal = true
    )
    .withDescription("javacOptions of the module and of the modules it depends on")
    .dependsOn(coreTasks.javacOptionsTask)
    .build { ctx =>
      (Seq(ctx.depResults._1) ++ ctx.transitiveResults.flatten.flatten).filter(_.nonEmpty).distinct
    }

  val docSiteTask = CachedTaskBuilder
    .make[DederPath](name = "docSite", category = "Documentation")
    .withDescription("HTML API docs of the module and of the modules it depends on, in one site")
    // runClasspath: compiles them all first, and hashes their classes dirs by content
    .dependsOn(coreTasks.runClasspathTask)
    .dependsOn(allSourcesTask)
    .dependsOn(allCompileOnlyJarsTask)
    .dependsOn(allScalacPluginsTask)
    .dependsOn(allScalacOptionsTask)
    .dependsOn(allJavacOptionsTask)
    .build { ctx =>
      val (runClasspath, allSources, allCompileOnlyJars, allScalacPlugins, allScalacOptions, allJavacOptions) =
        ctx.depResults
      val docClasspath = (Classpath(runClasspath) ++ Classpath(allCompileOnlyJars.files)).entries
      val modules = (ctx.module +: ctx.dependentModulesTree.flatten).distinctBy(_.id)
      val scalaModules = modules.collect { case m: ScalaModule => m }
      val siteDir = ctx.out / "site"
      os.remove.all(siteDir)
      os.makeDir.all(siteDir)
      val sourceDirs = allSources.map(_.absPath)
      if scalaModules.isEmpty then {
        val javaFiles = DocGenerator.filesIn(sourceDirs, Set("java"))
        if javaFiles.isEmpty then throw DederException(s"No Java sources to document for `${ctx.module.id}`")
        val javadocOptions = JavacOptions.forJavadoc(allJavacOptions.flatten)
        DocGenerator.javadoc(javaFiles, docClasspath, siteDir, Seq("-doctitle", ctx.module.id) ++ javadocOptions)
      } else {
        val scalaLines = scalaModules.groupBy(m => scalaLine(m.scalaVersion))
        if scalaLines.size > 1 then
          throw DederException(
            s"docSite needs one Scala version line, but `${ctx.module.id}` and its dependencies use " +
              scalaLines.toSeq
                .sortBy(_._1)
                .map((line, ms) => s"Scala $line (${ms.map(_.id).mkString(", ")})")
                .mkString(" and ")
          )
        // the newest version, which reads the .tasty files of older ones
        val scalaVersion =
          scalaModules.map(_.scalaVersion).sortWith((a, b) => coursierapi.Version.compare(a, b) < 0).last
        if scalaVersion.startsWith("3.") then {
          val tastyFiles = DocGenerator.filesIn(scalaModules.map(m => DederGlobals.classesDir(m.id)), Set("tasty"))
          if tastyFiles.isEmpty then throw DederException(s"No .tasty files to document for `${ctx.module.id}`")
          DocGenerator.scaladoc3(
            scalaVersion,
            tastyFiles,
            docClasspath,
            siteDir,
            extraArgs = Seq("-project", ctx.module.id),
            ctx.dependencyResolver,
            ctx.notifications
          )
        } else {
          val compilerJars = ctx.dependencyResolver.fetchFiles(
            Seq(Dependency.make(s"org.scala-lang:scala-compiler:${scalaVersion}", scalaVersion)),
            Some(ctx.notifications)
          )
          DocGenerator.scaladoc2(
            compilerJars,
            DocGenerator.filesIn(sourceDirs, Set("scala", "java")),
            docClasspath,
            siteDir,
            extraArgs = Seq("-doc-title", ctx.module.id) ++
              DocGenerator.scaladoc2Options(allScalacOptions.flatten, allScalacPlugins.files)
          )
        }
        if !os.exists(siteDir / "index.html") then
          throw DederException(s"Scaladoc generated no docs for `${ctx.module.id}`, see the errors above")
      }
      DederPath(siteDir / "index.html")
    }

  /** `3` for Scala 3, `2.13` / `2.12` for Scala 2. */
  private def scalaLine(scalaVersion: String): String =
    if scalaVersion.startsWith("3.") then "3" else scalaVersion.split('.').take(2).mkString(".")

  val publishArtifactsTask = CachedTaskBuilder
    .make[Option[PublishArtifactsRes]](
      name = "publishArtifacts",
      category = "Publishing"
    )
    .withDescription("Assemble JAR, source, javadoc, and POM publication artifacts")
    .dependsOn(coreTasks.scalaVersionTask)
    .dependsOn(pomSettingsTask)
    .dependsOn(moduleDepsPomSettingsTask)
    .dependsOn(coreTasks.mandatoryDependenciesTask)
    .dependsOn(coreTasks.dependenciesTask)
    .dependsOn(jarTask)
    .dependsOn(sourcesJarTask)
    .dependsOn(javadocJarTask)
    .dependsOn(coreTasks.bomsTask)
    .dependsOn(coreTasks.forcedCoordinatesTask)
    .dependsOn(managedModulesTask)
    .dependsOn(coreTasks.allDependenciesTask)
    .dependsOn(coreTasks.compileOnlyDependenciesTask)
    .withCacheVersion(2) // provided dependencies, and only the forced versions that are used in the POM
    .build { ctx =>
      val (
        scalaVersion,
        pomOpt,
        moduleDepsPomSettings,
        mandatoryDependencies,
        dependencies,
        jar,
        sourcesJarOpt,
        javadocJarOpt,
        boms,
        forcedVersions,
        managedModules,
        transitiveDependencies,
        compileOnlyDependencies
      ) = ctx.depResults
      pomOpt.zip(sourcesJarOpt).zip(javadocJarOpt).map { case ((pom, sourcesJar), javadocJar) =>
        val artifactBaseName = s"${pom.artifactId}-${pom.version}"
        val artifactsDir = ctx.out / "artifacts"
        os.remove.all(artifactsDir)
        os.makeDir.all(artifactsDir)
        val isBom = ctx.module.isInstanceOf[BomModule]
        if !isBom then {
          os.copy.over(jar.absPath, artifactsDir / s"${artifactBaseName}.jar")
          os.copy.over(sourcesJar.absPath, artifactsDir / s"${artifactBaseName}-sources.jar")
          os.copy.over(javadocJar.absPath, artifactsDir / s"${artifactBaseName}-javadoc.jar")
        }
        val pomSettings = ctx.module match {
          case jm: JavaModule => jm.pomSettings
        }
        val allDependencies = ForcedVersions.applyTo(mandatoryDependencies, forcedVersions) ++ dependencies
        // Forced versions are often shared by all modules, users of this one only need those of its own libraries.
        val usedForcedVersions =
          if isBom || forcedVersions.isEmpty then forcedVersions
          else {
            val used = ctx.dependencyResolver
              .resolveTransitiveCoordinates(mandatoryDependencies ++ transitiveDependencies, Some(ctx.notifications))
              .map((org, name, _) => s"$org:$name")
              .toSet
            forcedVersions.filter(coordinate => used(coordinate.split(":", 3).take(2).mkString(":")))
          }
        // drop index 0 (self), keep index 1 (direct module deps' pom settings)
        val moduleDepsPomSettingsClean = moduleDepsPomSettings.drop(1).flatten
        val pomXmlContent =
          PomGenerator.generate(
            pom.groupId,
            pom.artifactId,
            pom.version,
            allDependencies,
            pomSettings,
            moduleDepsPomSettingsClean,
            boms,
            usedForcedVersions,
            packaging = if isBom then "pom" else "jar",
            managedModules = managedModules,
            providedDependencies = compileOnlyDependencies
          )
        val pomXmlPath = artifactsDir / s"${artifactBaseName}.pom"
        os.write.over(pomXmlPath, pomXmlContent)
        PublishArtifactsRes(pom, artifactsDir)
      }
    }

  val publishLocalTask = TaskBuilder
    .make[Option[os.Path]](
      name = "publishLocal",
      enabled = { case jm: JavaModule => jm.publish },
      category = "Publishing",
      transitive = true
    )
    .withDescription("Publish artifacts to the local Maven repository")
    .dependsOn(publishArtifactsTask)
    .build { ctx =>
      val publishArtifactsResOpt = ctx.depResults._1
      publishArtifactsResOpt.flatMap { publishArtifactsRes =>
        val pom = publishArtifactsRes.pom
        val artifacts = os.list(publishArtifactsRes.outDir)
        // copy to staging dir so checksums don't pollute publishArtifacts output
        val stagingDir = ctx.out / "staging"
        os.remove.all(stagingDir)
        os.makeDir.all(stagingDir)
        artifacts.foreach(f => os.copy(f, stagingDir / f.last))
        val stagingFiles = os.list(stagingDir)
        // generate hashes
        val allFiles = stagingFiles.flatMap { f =>
          Seq(f) ++ Hasher.generateChecksums(f)
        }
        ctx.module match {
          case javaModule: JavaModule =>
            val customRepoPath = Option(javaModule.publishLocalTo).map { pathStr =>
              scala.util.Try(os.RelPath(pathStr))
                .map(rel => DederGlobals.projectRootDir / rel)
                .getOrElse(
                  scala.util.Try(os.Path(pathStr))
                    .getOrElse(throw DederException(
                      s"Invalid publishLocalTo path '${pathStr}' for module '${javaModule.id}'. " +
                        "Provide a valid relative or absolute path."
                    ))
                )
            }
            val publisher = Publisher(ctx.notifications, ctx.module.id)
            Some(publisher.publishLocalM2(pom, allFiles, customRepoPath))
          case _ => None
        }
      }
    }

  val publishTask = TaskBuilder
    .make[Option[PomSettings]](
      name = "publish",
      enabled = { case jm: JavaModule => jm.publish },
      category = "Publishing",
      transitive = true
    )
    .withDescription("Publish artifacts to the configured remote repository; returns the published groupId/artifactId/version")
    .dependsOn(publishArtifactsTask)
    .build { ctx =>
      val publishArtifactsResOpt = ctx.depResults._1
      publishArtifactsResOpt.map { publishArtifactsRes =>
        val pom = publishArtifactsRes.pom
        val artifacts = os.list(publishArtifactsRes.outDir)
        // copy to staging dir so signing and checksums don't pollute publishArtifacts output
        val stagingDir = ctx.out / "staging"
        os.remove.all(stagingDir)
        os.makeDir.all(stagingDir)
        artifacts.foreach(f => os.copy(f, stagingDir / f.last))
        val stagingFiles = os.list(stagingDir)

        val javaModule = ctx.module match {
          case jm: JavaModule => jm
          case other => throw RuntimeException(s"Module '${other.id}' does not support publish")
        }
        val publishTo = javaModule.publishTo
        if publishTo == null then
          throw RuntimeException(
            s"publishTo is not configured for module '${ctx.module.id}' in deder.pkl. " +
              "Add e.g. `publishTo = new SonatypeCentralRepo { id = \"my-sonatype\" }` to the module definition."
          )

        // validate POM settings for Sonatype Central before attempting credentials
        publishTo match {
          case _: SonatypeCentralRepo =>
            val pomFile = os.list(publishArtifactsRes.outDir).find(_.ext == "pom").getOrElse {
              throw RuntimeException(s"Generated POM for module '${ctx.module.id}' was not found")
            }
            PublishValidator.validateForSonatypeCentral(
              ctx.module.id,
              javaModule.pomSettings,
              pom.version,
              pomFile
            )
          case _ =>
        }

        val credentialsFile = os.home / ".deder/credentials.pkl"
        val credentialsOpt = if os.exists(credentialsFile) then
          CredentialsParser.parse(credentialsFile) match {
            case Right(c) => Some(c)
            case Left(err) => throw RuntimeException(err)
          }
        else
          None

        val clientEnv = RequestContext.current.get().envVars

        val creds = CredentialsResolver.resolve(publishTo, credentialsOpt, clientEnv, sys.env)

        val publisher = Publisher(ctx.notifications, ctx.module.id)

        publishTo match {
          case _: SonatypeCentralRepo =>
            val scCreds = creds.asInstanceOf[SonatypeCentralCredentials]
            PgpSigner.signFiles(
              stagingFiles,
              scCreds.pgpSecret,
              scCreds.pgpPassphrase.toCharArray,
              ctx.dependencyResolver,
              ctx.notifications
            )
            val allFiles = stagingFiles.flatMap { f =>
              val signatureFile = f / os.up / s"${f.last}.asc"
              // Central requires checksums only for artifacts, not for .asc signatures
              Seq(f, signatureFile) ++ Hasher.generateChecksums(f)
            }
            // clean previous output (but keep staging dir), then assemble final bundle
            os.remove.all(ctx.out / "final")
            os.remove.all(ctx.out / s"${pom.artifactId}_bundle.zip")
            val filesDir =
              ctx.out / "final" / os.SubPath(s"${pom.groupId.replace('.', '/')}/${pom.artifactId}/${pom.version}")
            os.makeDir.all(filesDir)
            allFiles.foreach(f => os.copy(f, filesDir / f.last))
            val filesZip = ctx.out / s"${pom.artifactId}_bundle.zip"
            os.zip(filesZip, Seq(ctx.out / "final"))
            publisher.publishSonatypeCentral(publishTo.id, scCreds.username, scCreds.password, pom, filesZip)

          case _: SonatypeSnapshotRepo =>
            val ssCreds = creds.asInstanceOf[SonatypeSnapshotCredentials]
            val allFiles = stagingFiles.flatMap(f => Seq(f) ++ Hasher.generateChecksums(f))
            publisher.publishSonatypeSnapshot(publishTo.id, ssCreds.username, ssCreds.password, pom, allFiles)

          case mavenRepo: MavenRepo =>
            val baCreds = creds.asInstanceOf[BasicAuthCredentials]
            // Maven Resolver writes the checksums and maven-metadata.xml itself
            MavenDeployer.deploy(
              mavenRepo.id,
              mavenRepo.url.stripSuffix("/"),
              baCreds.username,
              baCreds.password,
              pom,
              stagingFiles,
              ctx.out / "deploy-local-repo",
              ctx.dependencyResolver,
              ctx.notifications,
              ctx.module.id
            )
        }
        pom
      }
    }

  val all: Seq[Task[?, ?, ?]] = Seq(
    versionTask,
    manifestSettingsTask,
    pomSettingsTask,
    finalManifestSettingsTask,
    jarTask,
    allJarsTask,
    assemblyDepsTask,
    shadeRulesFileTask,
    shadeRulesTask,
    assemblyTask,
    moduleDepsPomSettingsTask,
    managedModulesPomSettingsTask,
    managedModulesTask,
    sourcesJarTask,
    javadocJarTask,
    allSourcesTask,
    allCompileOnlyJarsTask,
    allScalacPluginsTask,
    allScalacOptionsTask,
    allJavacOptionsTask,
    docSiteTask,
    publishArtifactsTask,
    publishLocalTask,
    publishTask
  )

}
