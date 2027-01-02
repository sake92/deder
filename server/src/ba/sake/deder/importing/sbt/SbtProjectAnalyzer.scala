package ba.sake.deder.importing.sbt

import ba.sake.deder.core.{ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.config.DederProject
import ba.sake.deder.importing.common.*

class SbtProjectAnalyzer(
    serverNotificationsLogger: ServerNotificationsLogger,
    environment: Map[String, String] = sys.env
) {

  import SbtProjectAnalyzer._

  def analyze(
      allExportedModules: IndexedSeq[ExportedProjectExportFile]
  ): DederBuild = {
    val (sbtPlugins, exportedSbtModules) = allExportedModules.partition(_.isSbtPlugin)
    if sbtPlugins.nonEmpty then {
      val ids = sbtPlugins.map(_.id).distinct.sorted.mkString(", ")
      serverNotificationsLogger.add(
        ServerNotification.logWarning(s"Left out sbt plugins, only sbt can build them: $ids")
      )
    }
    var filteredDepCount = 0

    serverNotificationsLogger.add(ServerNotification.logInfo(s"Discovered ${exportedSbtModules.length} modules"))

    // ---- PASS 1: group modules by cross-project root ----

    val grouped = exportedSbtModules
      .map(_.atMatrixBase)
      .map(pe => pe.copy(payload = pe.payload.copy(externalDependencies = pe.externalDependencies.filter(isOnClasspath))))
      .groupBy { pe =>
        val absPath = os.Path(pe.base)
        val last = absPath.last
        // more matrices can have the same base
        if pe.isFromMatrix then (absPath, Some(pe.name))
        else if (Set("jvm", "js", "native", ".jvm", ".js", ".native").contains(last)) (absPath / os.up, None)
        else (absPath, None)
      }
      .toSeq
      .flatMap { case ((rootPath, _), modules) =>
        // a matrix can have custom axes, then there are more projects for the same platform and Scala version
        def platformAndVersion(pe: ExportedProjectExportFile) =
          (SbtPlatforms.isScalaJs(pe), SbtPlatforms.isScalaNative(pe), pe.exportedScalaVersion)
        if modules.exists(_.isFromMatrix) && modules.distinctBy(platformAndVersion).size < modules.size then
          modules.map(pe => RawGroup(rootPath, Seq(pe)))
        // plain JVM projects can live in `.js` / `.native` directories too, e.g. tests that run a linked app
        else if modules.forall(SbtProjectAnalyzer.isOnDeclaredPlatform) then Seq(RawGroup(rootPath, modules))
        else modules.groupBy(pe => os.Path(pe.base)).map(RawGroup(_, _)).toSeq
      }

    val (retainedGroups, skippedGroups) = skipAggregateOnlyRootGroups(grouped)
    skippedGroups.foreach { case (rawGroup, reasons) =>
      val root = rawGroup.rootPath.relativeTo(os.pwd).toString match {
        case "" => "."
        case r  => r
      }
      val ids = rawGroup.modules.map(_.id).distinct.sorted.mkString(",")
      serverNotificationsLogger.add(
        ServerNotification.logInfo(
          s"Skipping aggregate-only sbt group '$ids' at '$root' because: ${reasons.mkString(", ")}"
        )
      )
    }

    // Build group infos and global id mapping
    val groupInfos = {
      val byName = retainedGroups.groupBy(rg => buildGroupInfo(rg, useId = false).builderVarName)
      byName.values.toSeq.flatMap(rgs => rgs.map(buildGroupInfo(_, useId = rgs.size > 1)))
    }
    val globalIdMap: Map[(String, String), ResolvedModuleRef] = groupInfos.flatMap(_.sbtIdToRef).toMap
    val refsByProject: Map[String, Seq[(String, ResolvedModuleRef)]] =
      groupInfos.flatMap(gi => gi.concreteExports.map(ce =>
        ce.sbtProjectId -> (ce.scalaVersion -> ResolvedModuleRef(
          targetGroup = gi.builderVarName,
          targetPlatform = ce.platform,
          targetScalaVersion = ce.scalaVersion
        ))
      )).groupBy(_._1).view.mapValues(_.map(_._2)).toMap

    serverNotificationsLogger.add(
      ServerNotification.logInfo(
        s"Resolved ${groupInfos.size} module groups, ${globalIdMap.size} id mappings (skipped ${skippedGroups.size} aggregate-only roots)"
      )
    )

    // ---- Topological sort ----
    val sortedGroups = topoSort(groupInfos, globalIdMap, refsByProject)
    serverNotificationsLogger.add(
      ServerNotification.logInfo(
        s"Sorted order: ${sortedGroups.map(_.builderVarName).mkString(", ")}"
      )
    )

    val generatedSources = GeneratedSources.plan(sortedGroups.map { gi =>
      val exports = gi.concreteExports.map(_.exportedModule)
      GeneratedSources.Group(gi.builderVarName, SbtProjectAnalyzer.sourceBase(gi.layout, os.Path(exports.head.base)), exports)
    })
    _generatedFileCopies = generatedSources.copies

    val moduleGroups = sortedGroups.map { gi =>
      val concreteModules = gi.concreteExports.map { concreteExport =>
        val (moduleDef, filtered) = buildModuleDef(
          concreteExport.exportedModule,
          concreteExport.scalaVersion,
          globalIdMap,
          refsByProject,
          exports = allExportedModules,
          layout = gi.layout,
          generatedSourceDirs = generatedSources.dirs,
          isJs = concreteExport.platform == "js",
          isNative = concreteExport.platform == "native"
        )
        filteredDepCount += filtered
        ConcreteModule(
          sbtProjectId = concreteExport.sbtProjectId,
          scalaVersion = concreteExport.scalaVersion,
          platform = concreteExport.platform,
          module = moduleDef
        )
      }

      ModuleGroup(
        builderVarName = gi.builderVarName,
        root = gi.root,
        layout = gi.layout,
        crossScalaVersions = gi.crossScalaVersions,
        concreteModules = concreteModules,
        usesTpolecat = gi.usesTpolecat,
        usesTypelevel = gi.usesTypelevel
      )
    }

    _cachedSummary = buildSummary(moduleGroups, filteredDepCount)

    DederBuild(
      moduleGroups = moduleGroups,
      repositories = exportedSbtModules.flatMap(_.repositories).distinct.map(RepositoryDef.apply)
    )
  }

  def summary(): ImportSummary = _cachedSummary

  /** Generated sources and resources to copy, target -> source. */
  def generatedFileCopies(): Map[os.Path, os.Path] = _generatedFileCopies

  // ---- private state ----

  private var _generatedFileCopies: Map[os.Path, os.Path] = Map.empty

  private var _cachedSummary: ImportSummary = ImportSummary(0, 0, 0, 0, 0, Seq.empty)

  // ---- internal types ----

  private case class RawGroup(rootPath: os.Path, modules: Seq[ExportedProjectExportFile])

  private case class ConcreteExport(
      sbtProjectId: String,
      scalaVersion: String,
      platform: String,
      exportedModule: ExportedProjectExportFile
  )

  private case class ResolvedModuleRef(
      targetGroup: String,
      targetPlatform: String,
      targetScalaVersion: String
  )

  private case class GroupInfo(
      builderVarName: String,
      root: String,
      layout: DederProject.DirLayout,
      crossScalaVersions: Seq[String],
      sbtIdToRef: Map[(String, String), ResolvedModuleRef],
      concreteExports: Seq[ConcreteExport],
      usesTpolecat: Boolean = false,
      usesTypelevel: Boolean = false
  )

  /** @param useId
    *   whether to use the unique sbt id instead of the project name, for groups with the same name
    */
  private def buildGroupInfo(rg: RawGroup, useId: Boolean): GroupInfo = {
    val root = rg.rootPath.relativeTo(os.pwd).toString match {
      case "" => "."
      case r  => r
    }

    val mainModule = rg.modules
      .find(pe => !pe.id.endsWith("Test") && !pe.id.contains("JS") && !pe.id.contains("Native"))
      .getOrElse(rg.modules.head)

    val allPlugins = rg.modules.flatMap(_.plugins).distinct
    val usesTpolecat = allPlugins.exists(p => p.contains("org.typelevel.sbt.tpolecat"))
    val usesTypelevel = allPlugins.exists(p => p.contains("org.typelevel.sbt.Typelevel"))
    val layout = SbtProjectAnalyzer.detectLayout(allPlugins, rg.rootPath.toString)
    val isCross = layout == DederProject.DirLayout.SBT_CROSS_FULL ||
      layout == DederProject.DirLayout.SBT_CROSS_PURE ||
      layout == DederProject.DirLayout.SBT_CROSS_DUMMY

    val concreteExports = rg.modules.map { pe =>
      val platform =
        if isCross then platformRefName(pe)
        else if SbtPlatforms.isScalaJs(pe) then "js"
        else if SbtPlatforms.isScalaNative(pe) then "native"
        else "main"
      ConcreteExport(
        sbtProjectId = pe.id,
        scalaVersion = pe.exportedScalaVersion,
        platform = platform,
        exportedModule = pe
      )
    }

    val allScalaVersions = concreteExports.map(_.scalaVersion).distinct
    val crossScalaVersions = if allScalaVersions.size > 1 then allScalaVersions else Seq.empty

    val rawName = ImportingUtils.sanitizeId(if useId then mainModule.id else mainModule.name)
    val baseName = if (isCross) rawName.replaceFirst("(?i)jvm$", "") else rawName
    val builderVarName = baseName.replaceAll("[.-]", "_").replaceAll("[^a-zA-Z0-9_]", "")

    val sbtIdToRef = concreteExports
      .groupBy(concreteExport => (concreteExport.sbtProjectId, concreteExport.scalaVersion))
      .collect { case (key, Seq(concreteExport)) =>
        key -> ResolvedModuleRef(
          targetGroup = builderVarName,
          targetPlatform = concreteExport.platform,
          targetScalaVersion = concreteExport.scalaVersion
        )
      }

    GroupInfo(
      builderVarName,
      root,
      layout,
      crossScalaVersions,
      sbtIdToRef,
      concreteExports,
      usesTpolecat,
      usesTypelevel
    )
  }

  // ---- ModuleDef construction ----

  private def buildModuleDef(
      pe: ExportedProjectExportFile,
      dependerScalaVersion: String,
      idMap: Map[(String, String), ResolvedModuleRef],
      refsByProject: Map[String, Seq[(String, ResolvedModuleRef)]],
      exports: Seq[ExportedProjectExportFile],
      layout: DederProject.DirLayout,
      generatedSourceDirs: Map[GeneratedSources.Key, os.Path],
      isJs: Boolean = false,
      isNative: Boolean = false
  ): (ModuleDef, Int) = {
    val (compileDeps, pluginDeps, testDeps, filteredCount) = partitionDeps(pe)
    // e.g. the JUnit plugin of Scala.js
    val testPluginDeps = pe.externalDependencies
      .filter(d => SbtProjectAnalyzer.isTestPluginDependency(d) && !isIgnoredDep(d))
      .map(toDepDef(_, pe.scalaVersion))
      .distinct
    // sbt doesn't pass optional dependencies on to other projects, and neither does Deder with compileOnlyDeps
    val providedDeps = (SbtProjectAnalyzer.providedDependencies(pe, exports) ++
      pe.externalDependencies.filter(d => SbtProjectAnalyzer.isOptionalDependency(d) && !isIgnoredDep(d))).distinct
    val annotationProcessors = pe.externalDependencies.filter { d =>
      val isMainDep = d.configurations.forall(c => !c.contains("test") && !c.contains("plugin"))
      isMainDep && ImportingUtils.isAnnotationProcessor(d.organization, d.name)
    }
    // sbt has provided and optional dependencies on the test classpath too, Deder's compileOnlyDeps are only there when compiling
    val providedTestDepDefs = providedDeps.filterNot(annotationProcessors.contains).map(toDepDef(_, pe.scalaVersion))
    pe.interProjectDependencies
      .map(_.project)
      .distinct
      .filter(resolveInterProjectRef(_, dependerScalaVersion, idMap, refsByProject).isEmpty)
      .foreach { project =>
        val message = s"${pe.id} depends on $project, which has no version for Scala $dependerScalaVersion. Left it out."
        warnOnce(message)
      }
    def moduleDepsOf(from: String) = (for
      ipde <- pe.interProjectDependencies
      to <- SbtProjectAnalyzer.targetConfigurations(ipde.configuration, from.toLowerCase)
      ref <- resolveInterProjectRef(ipde.project, dependerScalaVersion, idMap, refsByProject)
      extraModule = exports.find(_.id == ipde.project).flatMap(_.extraConfigurations.find(_.name.toLowerCase == to)).map(_.name)
    yield refToModuleDepRef(ref, isTest = to == "test").copy(extraModule = extraModule)).distinct
    val moduleDeps = moduleDepsOf("compile")
    val testModuleDeps = moduleDepsOf("test")
    // the test framework can come from another project, e.g. `testkit % Test`
    val hasTests = testDeps.nonEmpty || testModuleDeps.nonEmpty
    val providedTestDeps = if hasTests then providedTestDepDefs else Seq.empty

    // Publish info
    if pe.plugins.exists(_.endsWith("SbtOsgi")) then
      warnOnce("The sbt build adds OSGi headers to the manifests of JARs (sbt-osgi), Deder doesn't.")
    val publish = if (!pe.publishSkip && (pe.organization.nonEmpty || pe.version.nonEmpty)) {
      Some(
        PublishInfo(
          organization = pe.organization,
          artifactName = pe.artifactName,
          version = pe.version,
          description = if (pe.description.nonEmpty) Some(pe.description) else None,
          homepage = pe.homepage,
          developers = pe.developers.flatMap(d => DeveloperDef.of(Some(d.id), Some(d.name), Some(d.email))),
          licenses = pe.licenses.map(l => LicenseDef(l.name, l.url)),
          scmInfo = pe.scmInfo.map(s => ScmDef(s.browseUrl, s.connection, s.devConnection)),
          versionScheme = pe.versionScheme
        )
      )
    } else None

    val sourceRelBase = SbtProjectAnalyzer.sourceBase(layout, os.Path(pe.base))

    val filteredSources = SbtProjectAnalyzer.filterManagedDirs(pe.main.sourceDirs)
    val filteredTestSources = SbtProjectAnalyzer.filterManagedDirs(pe.test.sourceDirs)
    val filteredResources = SbtProjectAnalyzer.filterManagedDirs(pe.main.resourceDirs)
    val filteredTestResources = SbtProjectAnalyzer.filterManagedDirs(pe.test.resourceDirs)

    val outsideDirs = (filteredSources ++ filteredTestSources ++ filteredResources ++ filteredTestResources)
      .map(os.Path(_, os.Path(pe.base)))
      .filter(dir => !dir.startsWith(os.pwd) && os.exists(dir))
    if outsideDirs.nonEmpty then
      warnOnce(s"Left out source directories of ${pe.id} that are outside of this build: ${outsideDirs.distinct.mkString(" ")}")

    val relSourceDirs = SbtProjectAnalyzer.relativizeTo(sourceRelBase, filteredSources)
    val relTestSourceDirs = SbtProjectAnalyzer.relativizeTo(sourceRelBase, filteredTestSources)
    val relResourceDirs = SbtProjectAnalyzer.relativizeTo(sourceRelBase, filteredResources)
    val relTestResourceDirs = SbtProjectAnalyzer.relativizeTo(sourceRelBase, filteredTestResources)

    // only existing ones: sbt lists many directories that could exist, for each platform and Scala version
    def nonStandardDirs(dirs: Seq[String]) =
      SbtProjectAnalyzer.dirsMissingInLayout(dirs, layout, pe.scalaVersion).filter(d => os.exists(sourceRelBase / os.RelPath(d)))
    def generatedDir(configuration: ConfigurationExport, isResource: Boolean = false) = SbtProjectAnalyzer.relativizeTo(
      sourceRelBase,
      generatedSourceDirs.get(GeneratedSources.Key(pe.id, pe.scalaVersion, configuration.name, isResource)).map(_.toString).toSeq
    )
    val finalSourceDirs = nonStandardDirs(relSourceDirs) ++ generatedDir(pe.main)
    val finalTestSourceDirs = nonStandardDirs(relTestSourceDirs) ++ generatedDir(pe.test)
    val finalResourceDirs = nonStandardDirs(relResourceDirs) ++ generatedDir(pe.main, isResource = true)
    val finalTestResourceDirs = nonStandardDirs(relTestResourceDirs) ++ generatedDir(pe.test, isResource = true)

    def runsInProjectRoot(configuration: ConfigurationExport) =
      !configuration.fork || configuration.baseDirectory.exists(os.Path(_) == os.pwd)

    // pe has only the dependencies of main and test
    val allDependencies =
      exports.find(e => e.id == pe.id && e.scalaVersion == pe.scalaVersion).fold(pe.externalDependencies)(_.externalDependencies)
    val extraModules = pe.extraConfigurations.map { configuration =>
      def ownDirs(dirsOf: ConfigurationExport => Seq[String]) = {
        val inherited = dirsOf(pe.main) ++ (if configuration.extendsTest then dirsOf(pe.test) else Seq.empty)
        SbtProjectAnalyzer
          .relativizeTo(sourceRelBase, SbtProjectAnalyzer.filterManagedDirs(dirsOf(configuration).diff(inherited)))
          .filter(d => os.exists(sourceRelBase / os.RelPath(d)))
      }
      val ownDeps = allDependencies
        .filter(d => SbtProjectAnalyzer.isDependencyOf(d, configuration.name) && !isIgnoredDep(d))
        .map(toDepDef(_, pe.scalaVersion))
      val own = refOf(pe, idMap)
      val extended = pe.extraConfigurations.filter(c => configuration.`extends`.contains(c.name)).map(_.name)
      ExtraModule(
        name = configuration.name,
        isTest = configuration.isTest,
        scalacOptions = SbtProjectAnalyzer.importedScalacOptions(configuration.scalacOptions),
        javacOptions = configuration.javacOptions,
        sources = ownDirs(_.sourceDirs) ++ generatedDir(configuration),
        resources = ownDirs(_.resourceDirs) ++ generatedDir(configuration, isResource = true),
        // the test module passes on the provided ones
        deps = (ownDeps ++ (if configuration.isTest && !configuration.extendsTest then providedTestDepDefs else Seq.empty)).distinct,
        moduleDeps = (own.map(refToModuleDepRef(_, isTest = false)) ++
          own.filter(_ => configuration.extendsTest).map(refToModuleDepRef(_, isTest = true)) ++
          extended.flatMap(name => own.map(refToModuleDepRef(_, isTest = false).copy(extraModule = Some(name)))) ++
          moduleDepsOf(configuration.name)).distinct,
        jvmOptions = if isJs || isNative then Seq.empty else jvmOptions(pe, configuration, configuration.name),
        forkEnv = if isJs || isNative then Map.empty else forkEnv(pe, configuration, configuration.name),
        mainClass = if configuration.isTest then None else configuration.mainClass,
        testsRunInProjectRoot = runsInProjectRoot(configuration)
      )
    }

    val moduleDef = ModuleDef(
      scalaVersion = pe.scalaVersion,
      scalacOptions = SbtProjectAnalyzer.importedScalacOptions(pe.main.scalacOptions),
      javacOptions = pe.main.javacOptions,
      deps = compileDeps,
      scalacPluginDeps = pluginDeps,
      testScalacPluginDeps = testPluginDeps,
      testDeps = (testDeps ++ providedTestDeps).distinct,
      moduleDeps = moduleDeps,
      testModuleDeps = testModuleDeps,
      scalaJsVersion = Option.when(isJs)(extractScalaJsVersion(pe)),
      scalaNativeVersion = Option.when(isNative)(extractScalaNativeVersion(pe)),
      publish = publish,
      sources = finalSourceDirs,
      testSources = finalTestSourceDirs,
      resources = finalResourceDirs,
      testResources = finalTestResourceDirs,
      compileOnlyDeps = providedDeps.map(toDepDef(_, pe.scalaVersion)).distinct,
      annotationProcessorDeps = annotationProcessors.map(toDepDef(_, pe.scalaVersion)).distinct,
      semanticdbEnabled = pe.main.semanticdbEnabled,
      // sbt adds it to projects with `exportPipelining`, by default those with `usePipelining`
      pipelining = pe.main.scalacOptions.contains(SbtProjectAnalyzer.PickleWriteOption),
      testScalacOptions = Some(SbtProjectAnalyzer.importedScalacOptions(pe.test.scalacOptions)),
      testJavacOptions = Some(pe.test.javacOptions),
      platformProperties = SbtProjectAnalyzer.platformProperties(pe.payload),
      compileOrder = SbtProjectAnalyzer.compileOrder(pe.payload),
      testJvmOptions = jvmOptions(pe, pe.test, "Test"),
      testsRunInProjectRoot = runsInProjectRoot(pe.test),
      isTestSkipped = pe.test.skip,
      // sbt can publish every project by default, also applications. Maven Central needs a license.
      isPublished = publish.exists(_.licenses.nonEmpty),
      automaticModuleName = pe.automaticModuleName,
      mainClass = pe.main.mainClass,
      jvmOptions = if isJs || isNative || isOnlyForApp(pe, exports)(_.javaOptions) then Seq.empty else jvmOptions(pe, pe.main, "run"),
      forcedVersions = pe.dependencyOverrides
        .filterNot(isIgnoredDep)
        .map(d => toDepDef(d.copy(artifacts = Seq.empty, excludes = Seq.empty), pe.scalaVersion))
        .distinct,
      forkEnv = if isJs || isNative || isOnlyForApp(pe, exports)(_.envVars) then Map.empty else forkEnv(pe, pe.main, "run"),
      testForkEnv = if isJs || isNative then Map.empty else forkEnv(pe, pe.test, "Test"),
      extraModules = extraModules
    )
    (moduleDef, filteredCount)
  }

  /** Builds often set `run / javaOptions` or `run / envVars` for all projects, but only the app needs them. Without a main class in any of
    * the projects, they can be for each of them.
    */
  private def isOnlyForApp(pe: ExportedProjectExportFile, exports: Seq[ExportedProjectExportFile])(
      setting: ConfigurationExport => Any
  ): Boolean =
    pe.main.mainClass.isEmpty && exports.exists { app =>
      app.main.mainClass.nonEmpty && app.main.fork && setting(app.main) == setting(pe.main)
    }

  /** sbt ignores `javaOptions` if it doesn't fork. Paths in this checkout would only work on this machine. */
  private def jvmOptions(pe: ExportedProjectExportFile, configuration: ConfigurationExport, scope: String): Seq[String] = {
    val options = if configuration.fork then configuration.javaOptions.distinct else Seq.empty
    // can be a whole classpath
    def shortened(option: String) = if option.length > 80 then s"${option.take(80)}..." else option
    val (local, portable) = options.partition(_.contains(os.pwd.toString))
    if local.nonEmpty then
      warnOnce(
        s"Left out `$scope / javaOptions` of ${pe.id} that have paths of this machine, set them in deder.pkl yourself: ${local.map(shortened).mkString(" ")}"
      )
    portable
  }

  /** sbt ignores `envVars` if it doesn't fork. Values from the environment of this machine can be secrets. */
  private def forkEnv(pe: ExportedProjectExportFile, configuration: ConfigurationExport, scope: String): Map[String, String] = {
    val (local, portable) = (if configuration.fork then configuration.envVars else Map.empty).partition { (name, value) =>
      value.contains(os.pwd.toString) || SbtProjectAnalyzer.isFromEnvironment(name, value, environment)
    }
    if local.nonEmpty then
      warnOnce(
        s"Left out `$scope / envVars` of ${pe.id} that have paths or environment variables of this machine, set them in " +
          s"`forkEnv` in deder.pkl yourself: ${local.keys.toSeq.sorted.mkString(" ")}"
      )
    portable
  }

  private val warned = scala.collection.mutable.Set.empty[String]

  /** Projects of a build often have the same problem. */
  private def warnOnce(message: String): Unit =
    if warned.add(message) then serverNotificationsLogger.add(ServerNotification.logWarning(message))

  private def partitionDeps(pe: ExportedProjectExportFile): (Seq[DepDef], Seq[DepDef], Seq[DepDef], Int) = {
    val ignoredCount = pe.externalDependencies.count(isIgnoredDep)
    val compileDeps = pe.externalDependencies
      .filterNot(isIgnoredDep)
      .filterNot(d => d.configurations.exists(c => c.contains("plugin") || c.contains("test")))
      .filterNot(d => SbtProjectAnalyzer.isProvidedDependency(d) || SbtProjectAnalyzer.isOptionalDependency(d))
      .map(toDepDef(_, pe.scalaVersion))
      .distinct
    val pluginDeps = pe.externalDependencies
      .filter(d => SbtProjectAnalyzer.isPluginDependency(d) && !SbtProjectAnalyzer.isTestPluginDependency(d))
      .filterNot(isIgnoredDep)
      .map(toDepDef(_, pe.scalaVersion))
      .distinct
    val testDeps = pe.externalDependencies
      .filterNot(isIgnoredDep)
      .filter(d => d.configurations.exists(_.contains("test")))
      .filterNot(d => d.configurations.exists(_.contains("plugin")))
      .map(toDepDef(_, pe.scalaVersion))
      .distinct
    (compileDeps, pluginDeps, testDeps, ignoredCount)
  }

  private def extractScalaJsVersion(pe: ExportedProjectExportFile): String =
    pe.externalDependencies.collectFirst { case d if d.organization == "org.scala-js" && d.name.startsWith("scalajs-library") => d.revision }
      .getOrElse(throw new IllegalStateException(s"Missing scalaJsVersion for Scala.js module ${pe.id}"))

  private def extractScalaNativeVersion(pe: ExportedProjectExportFile): String =
    pe.externalDependencies.collectFirst { case d if d.organization == "org.scala-native" && d.name.startsWith("nativelib") => d.revision }
      .getOrElse(throw new IllegalStateException(s"Missing scalaNativeVersion for Scala Native module ${pe.id}"))

  private def toDepDef(d: DependencyExport, scalaVersion: String): DepDef = DepDef(
    formatted = SbtProjectAnalyzer.formatDependency(d, scalaVersion),
    organization = d.organization,
    name = d.name
  )

  /** The module of the project itself. */
  private def refOf(pe: ExportedProjectExportFile, idMap: Map[(String, String), ResolvedModuleRef]): Seq[ResolvedModuleRef] =
    idMap.get((pe.id, pe.exportedScalaVersion)).toSeq

  private def refToModuleDepRef(ref: ResolvedModuleRef, isTest: Boolean): ModuleDepRef =
    ModuleDepRef(
      targetGroup = ref.targetGroup,
      targetPlatform = ref.targetPlatform,
      targetScalaVersion = Some(ref.targetScalaVersion),
      isTest = isTest
    )

  // ---- Summary ----

  private def buildSummary(
      groups: Seq[ModuleGroup],
      filteredDepCount: Int
  ): ImportSummary = {
    val concreteModules = groups.flatMap(_.concreteModules)
    val allDeps = concreteModules.flatMap(cm => cm.module.deps ++ cm.module.compileOnlyDeps ++ cm.module.scalacPluginDeps ++ cm.module.testDeps)
    ImportSummary(
      modulesImported = concreteModules.map(_.module.extraModules.size + 2).sum,
      moduleGroups = groups.size,
      dependenciesMapped = allDeps.size,
      depsFiltered = filteredDepCount,
      depsSkipped = 0,
      errors = Seq.empty
    )
  }

  // ---- Topological sort ----

  private def topoSort(
      groups: Seq[GroupInfo],
      idMap: Map[(String, String), ResolvedModuleRef],
      refsByProject: Map[String, Seq[(String, ResolvedModuleRef)]]
  ): Seq[GroupInfo] = {
    val builderNames = groups.map(_.builderVarName).toSet
    val nameToGroup = groups.map(g => g.builderVarName -> g).toMap

    val depsOf: Map[String, Set[String]] = groups.map { gi =>
      val deps = gi.concreteExports
        .flatMap { concreteExport =>
          concreteExport.exportedModule.interProjectDependencies
            .filter(ipde => SbtProjectAnalyzer.targetConfigurations(ipde.configuration, "compile").nonEmpty)
            .flatMap(ipde =>
              resolveInterProjectRef(ipde.project, concreteExport.scalaVersion, idMap, refsByProject)
            )
            .map(_.targetGroup)
        }
        .filter(builderNames.contains)
      gi.builderVarName -> deps.toSet
    }.toMap

    val dependents: Map[String, Set[String]] = {
      val m = scala.collection.mutable.Map.empty[String, Set[String]].withDefaultValue(Set.empty)
      depsOf.foreach { case (dependent, deps) =>
        deps.foreach(d => m(d) = m(d) + dependent)
      }
      m.toMap
    }

    val inDegree = scala.collection.mutable.Map.from(
      groups.map(g => g.builderVarName -> depsOf(g.builderVarName).size)
    )
    val queue = scala.collection.mutable.Queue.from(
      groups.filter(g => inDegree(g.builderVarName) == 0)
    )
    val sorted = scala.collection.mutable.ListBuffer.empty[GroupInfo]

    while (queue.nonEmpty) {
      val g = queue.dequeue()
      sorted += g
      for (dependent <- dependents.getOrElse(g.builderVarName, Set.empty)) {
        inDegree(dependent) -= 1
        if (inDegree(dependent) == 0) {
          queue.enqueue(nameToGroup(dependent))
        }
      }
    }
    sorted.toSeq
  }

  private def platformRefName(pe: ExportedProjectExportFile): String = {
    val rawSegment = os.Path(pe.base).last
    if rawSegment.startsWith(".") then rawSegment.tail else rawSegment
  }

  private def resolveInterProjectRef(
      projectId: String,
      dependerScalaVersion: String,
      idMap: Map[(String, String), ResolvedModuleRef],
      refsByProject: Map[String, Seq[(String, ResolvedModuleRef)]]
  ): Option[ResolvedModuleRef] =
    idMap.get((projectId, dependerScalaVersion)).orElse {
      refsByProject.get(projectId).flatMap { refs =>
        // like sbt, any version that is binary compatible: the newest one that isn't newer than the module, if there is one
        def binaryVersion(v: String) = if v.startsWith("3.") then "3" else v.split("\\.").take(2).mkString(".")
        def ordered(v: String): Seq[Int] = v.split("[.-]").toSeq.map(_.toIntOption.getOrElse(0))
        import scala.math.Ordering.Implicits.seqOrdering
        val compatible = refs
          .filter((v, _) => binaryVersion(v) == binaryVersion(dependerScalaVersion))
          // don't guess when a project has more modules for a version
          .filter((v, _) => refs.count(_._1 == v) == 1)
          .sortBy((v, _) => ordered(v))
        val (notNewer, newer) = compatible.partition { (v, _) =>
          summon[Ordering[Seq[Int]]].lteq(ordered(v), ordered(dependerScalaVersion))
        }
        notNewer.lastOption.orElse(newer.headOption).map(_._2).orElse(Option.when(refs.size == 1)(refs.head._2))
      }
    }

  private def skipAggregateOnlyRootGroups(
      groups: Seq[RawGroup]
  ): (Seq[RawGroup], Seq[(RawGroup, Seq[String])]) = {
    val decisions = groups.map { group =>
      val projectIds = group.modules.map(_.id).toSet
      val atProjectRoot = group.rootPath == os.pwd
      val hasSiblingGroups = groups.exists(_.rootPath != group.rootPath)
      val hasIncomingRefs = groups
        .filterNot(_ == group)
        .exists(_.modules.exists(_.interProjectDependencies.exists(dep => projectIds.contains(dep.project))))
      val noIncomingRefs = !hasIncomingRefs
      val noOutgoingRefs = group.modules.forall(_.interProjectDependencies.isEmpty)
      val noCompileTestDeps = group.modules.forall { pe =>
        val (compileDeps, _, testDeps, _) = partitionDeps(pe)
        compileDeps.isEmpty && testDeps.isEmpty
      }
      val noRealSourcesOnDisk =
        if atProjectRoot && hasSiblingGroups then group.modules.forall(pe => !hasRealSourcesOnDisk(pe))
        else false
      val hasRootLikeNameCue = group.modules.exists(pe =>
        looksLikeRootName(pe.id) || looksLikeRootName(pe.name) || looksLikeRootName(pe.artifactName)
      )

      val scoredSignals = Seq(
        atProjectRoot -> "project root group",
        noIncomingRefs -> "no incoming refs",
        noOutgoingRefs -> "no outgoing inter-project deps",
        noCompileTestDeps -> "no compile/test deps",
        noRealSourcesOnDisk -> "no source/resource files on disk",
        hasSiblingGroups -> "other non-root groups exist",
        hasRootLikeNameCue -> "root-like naming cue",
      )
      val score = scoredSignals.count(_._1)
      val mandatory = atProjectRoot && noRealSourcesOnDisk && hasSiblingGroups
      val shouldSkip = mandatory && score >= 4
      val reasons = scoredSignals.collect { case (true, reason) => reason }

      (group, shouldSkip, reasons)
    }

    val kept = decisions.collect { case (group, false, _) => group }
    val skipped = decisions.collect { case (group, true, reasons) => (group, reasons) }
    (kept, skipped)
  }

  private def hasRealSourcesOnDisk(pe: ExportedProjectExportFile): Boolean = {
    val base = os.Path(pe.base)

    def resolveDir(rawDir: String): Option[os.Path] =
      try {
        val p = os.Path(rawDir, base)
        Option.when(os.exists(p) && os.isDir(p))(p)
      } catch case _: IllegalArgumentException => None

    def dirContainsAnyFile(dir: os.Path, filePredicate: os.Path => Boolean): Boolean =
      os.walk.stream(dir).exists(path => os.isFile(path) && filePredicate(path))

    val sourceLikeDirs = (pe.main.sourceDirs ++ pe.test.sourceDirs).flatMap(resolveDir)
    val resourceDirs = (pe.main.resourceDirs ++ pe.test.resourceDirs).flatMap(resolveDir)

    val hasSourceFile = sourceLikeDirs.exists(dir =>
      dirContainsAnyFile(dir, path => path.ext == "scala" || path.ext == "java")
    )
    val hasResourceFile = resourceDirs.exists(dir => dirContainsAnyFile(dir, _ => true))

    hasSourceFile || hasResourceFile
  }

  private def looksLikeRootName(value: String): Boolean = {
    val lower = value.toLowerCase
    lower == "root" || lower.contains("-root") || lower.contains("_root")
  }
}

object SbtProjectAnalyzer {

  private val IgnoredDeps = Set(
    ("org.scala-lang", "scala3-library"),
    ("org.scala-lang", "scala-library"),
    ("org.scala-js", "scalajs-library"),
    ("org.scala-js", "scalajs-scalalib"),
    ("org.scala-js", "scalajs-test-bridge"),
    ("org.scala-js", "scalajs-test-interface"),
    ("org.scala-js", "scalajs-compiler"),
    ("org.scala-native", "scala3lib"),
    ("org.scala-native", "scalalib"),
    ("org.scala-native", "javalib"),
    ("org.scala-native", "nativelib"),
    ("org.scala-native", "auxlib"),
    ("org.scala-native", "clib"),
    ("org.scala-native", "posixlib"),
    ("org.scala-native", "test-interface"),
    ("org.scala-native", "windowslib"),
    ("org.scala-native", "nscplugin")
  )

  /** Builds and sbt plugins can have their own configurations, e.g. `javafmtRuntime` with the jars of a formatter. */
  private def isOnClasspath(dep: DependencyExport): Boolean =
    dep.configurations.forall { configurations =>
      val names = configurations.split("[;,]").map(_.split("->").head.trim.toLowerCase)
      names.exists(n => ClasspathConfigurations.contains(n) || n.contains("plugin"))
    }

  private val ClasspathConfigurations = Set("compile", "runtime", "default", "optional", "provided", "test", "*")

  /** Whether Deder adds the dependency itself. */
  def isIgnoredDep(dep: DependencyExport): Boolean =
    // a library with only the interfaces, test frameworks compile against it
    dep.name != "test-interface-sbt-defs" && !isTestInterfaceOfMain(dep) && IgnoredDeps.exists { case (org, name) =>
      dep.organization == org && dep.name.startsWith(name)
    }

  /** Deder adds the test interface only to tests, but the main code of a test framework needs it too. */
  private def isTestInterfaceOfMain(dep: DependencyExport): Boolean =
    Set("scalajs-test-interface", "test-interface").contains(dep.name) &&
      dep.configurations.forall(_.split("[;,]").exists(_.split("->").head.trim == "compile"))

  /** Whether the project really is a Scala.js / Scala Native one if its directory is named like that. */
  private def isOnDeclaredPlatform(pe: ExportedProjectExportFile): Boolean = {
    def hasDependency(organization: String) = pe.externalDependencies.exists(_.organization == organization)
    pe.platform match {
      case ExportedPlatform.Js     => pe.plugins.exists(_.contains("ScalaJSPlugin")) || hasDependency("org.scala-js")
      case ExportedPlatform.Native =>
        pe.plugins.exists(_.contains("ScalaNativePlugin")) || hasDependency("org.scala-native")
      case ExportedPlatform.Jvm    => true
    }
  }

  /** `-scalajs` is added by Deder too. The source map URI has the path of this checkout and the current commit in it. */
  /** Values that Deder doesn't know are left out. */
  private[sbt] def platformProperties(pe: ProjectExport): Seq[PlatformProperty] = {
    def oneOf(name: String, value: String, default: String, others: String*) =
      Option.when(value == default || others.contains(value))(PlatformProperty(name, s"\"$value\"", s"\"$default\""))
    val js = pe.scalaJs.toSeq.flatMap { js =>
      val moduleKind = Map("NoModule" -> "no-module", "ESModule" -> "es-module", "CommonJSModule" -> "commonjs-module")
      moduleKind.get(js.moduleKind).map(kind => PlatformProperty("moduleKind", s"\"$kind\"", "\"no-module\""))
    }
    val native = pe.scalaNative.toSeq.flatMap { native =>
      native.multithreading.map(enabled => PlatformProperty("multithreading", enabled.toString, "null")).toSeq ++
        oneOf("gc", native.gc, "immix", "none", "boehm", "commix") ++
        oneOf("mode", native.mode, "debug", "release-fast", "release-full", "release-size") ++
        oneOf("lto", native.lto, "none", "thin", "full")
    }
    js ++ native
  }

  private def isScalaJsBuildOption(option: String): Boolean =
    option == "-scalajs" || option.startsWith("-P:scalajs:mapSourceURI:") || option.startsWith("-scalajs-mapSourceURI:")

  /** The directory that source directories of a module are relative to. */
  private def sourceBase(layout: DederProject.DirLayout, moduleBase: os.Path): os.Path =
    if shouldRelativizeToCrossRoot(layout, moduleBase.last) then moduleBase / os.up else moduleBase

  def lastIsPlatform(s: String, platform: String): Boolean =
    s == platform || s == s".$platform"

  def isPluginDependency(dep: DependencyExport): Boolean = {
    dep.configurations.exists(_.contains("plugin"))
  }

  private def isTestPluginDependency(dep: DependencyExport): Boolean =
    dep.configurations.exists(c => c.contains("test") && c.contains("plugin"))

  /** What `from` uses of the other project in a `dependsOn`, e.g. `compile` and `test` for `compile` in
    * `compile->compile,test;test->test`. Without an arrow, it's the main code of the other project.
    *
    * `optional` and `provided` are on the compile classpath too. Deder has no such module dependencies, so they are
    * normal ones.
    */
  def targetConfigurations(mapping: String, from: String): Seq[String] =
    mapping
      .split(";")
      .toSeq
      .map(_.split("->").map(_.split(",").map(_.trim.toLowerCase).toSeq))
      .collect {
        case Array(froms)      => froms -> Seq("compile")
        case Array(froms, tos) => froms -> tos
      }
      .collect { case (froms, tos) if froms.contains(from) || (from == "compile" && froms.exists(CompileClasspathConfigurations.contains)) => tos }
      .flatten
      .distinct

  private val CompileClasspathConfigurations = Set("default", "optional", "provided")

  /** Whether the dependency is in a custom configuration, e.g. `it,test` or `it->default`. */
  private def isDependencyOf(dep: DependencyExport, configuration: String): Boolean =
    dep.configurations.exists { configurations =>
      !configurations.contains("plugin") && configurations.split("[;,]").exists(_.split("->").head.trim.equalsIgnoreCase(configuration))
    }

  /** Whether the dependency is in the `Provided` configuration, e.g. `provided` or `provided->default;test`. */
  def isProvidedDependency(dep: DependencyExport): Boolean =
    dep.configurations.exists(_.split("[;,]").exists(_.split("->").head.trim == "provided"))

  /** Whether the dependency is only in the `Optional` configuration, e.g. `optional` or `optional;test`. */
  def isOptionalDependency(dep: DependencyExport): Boolean =
    dep.configurations.exists { configurations =>
      val names = configurations.split("[;,]").map(_.split("->").head.trim).toSet
      names.contains("optional") && !names.exists(Set("compile", "runtime", "default", "*").contains)
    }

  /** Also those of the projects that `pe` depends on with `provided->provided`, which sbt passes on. */
  def providedDependencies(pe: ExportedProjectExportFile, exports: Seq[ExportedProjectExportFile]): Seq[DependencyExport] = {
    def binaryVersion(e: ExportedProjectExportFile) = e.scalaVersion.split("\\.").take(if e.scalaVersion.startsWith("3") then 1 else 2).toSeq
    def collect(project: ExportedProjectExportFile, visited: Set[String]): Seq[DependencyExport] = {
      val inherited = project.interProjectDependencies
        .filter(d => !visited.contains(d.project) && targetConfigurations(d.configuration, "provided").contains("provided"))
        .flatMap { d =>
          val candidates = exports.filter(e => e.id == d.project && binaryVersion(e) == binaryVersion(pe))
          candidates.find(_.scalaVersion == pe.scalaVersion).orElse(candidates.headOption)
        }
      project.externalDependencies.filter(isProvidedDependency).filterNot(isIgnoredDep) ++
        inherited.flatMap(collect(_, visited ++ Set(project.id)))
    }
    collect(pe, Set.empty).distinct
  }

  /** Whether the build reads the value from the environment, maybe under another name. Short values can be the same by
    * chance.
    */
  private[sbt] def isFromEnvironment(name: String, value: String, environment: Map[String, String]): Boolean =
    environment.get(name).contains(value) || (value.length >= 8 && environment.valuesIterator.contains(value))

  def formatDependency(dep: DependencyExport, scalaVersion: String): String = {
    val binaryVersion = if scalaVersion.startsWith("3") then "3" else scalaVersion.split("\\.").take(2).mkString(".")
    // e.g. the _2.13 artifact in a Scala 3 project
    val otherBinaryVersion = (dep.crossVersion, binaryVersion) match {
      case ("for3Use2_13", "3")    => Some("2.13")
      case ("for2_13Use3", "2.13") => Some("3")
      case _                       => None
    }
    if otherBinaryVersion.nonEmpty then {
      val platformSuffix = dep.platformOpt match {
        case Some("ScalaJS")     => "_sjs1"
        case Some("ScalaNative") => "_native0.5"
        case _                   => ""
      }
      val artifact = s"${dep.name}$platformSuffix${otherBinaryVersion.fold("")(v => s"_$v")}"
      return s"${dep.organization}:$artifact:${dep.revision}${formatArtifact(dep)}${formatExcludes(dep)}"
    }
    val scalaColon = dep.crossVersion match {
      case "full" | "patch"                         => ":::"
      case "binary" | "for3Use2_13" | "for2_13Use3" => "::"
      case _                                        => ":"
    }
    val platformColon = dep.platformOpt match {
      case Some(_) => "::"
      case None    => ":"
    }
    s"${dep.organization}$scalaColon${dep.name}$platformColon${dep.revision}${formatArtifact(dep)}${formatExcludes(dep)}"
  }

  private def formatArtifact(dep: DependencyExport): String =
    dep.artifacts.headOption.fold("") { a =>
      val extension = Option.when(a.extension != "jar")(s",type=${a.extension},ext=${a.extension}")
      a.classifier.fold("")(c => s",classifier=$c") + extension.getOrElse("")
    }

  private def formatExcludes(dep: DependencyExport): String =
    dep.excludes.map(e => s",exclude=${e.organization}%${e.name}").mkString

  def filterManagedDirs(dirs: Seq[String]): Seq[String] =
    dirs.filterNot { d =>
      val segments = d.split("/").toSet
      segments.contains("src_managed") ||
      segments.contains("resource_managed") ||
      d.contains("/target/")
    }

  /** Modules can also use directories of the build that are outside of them, e.g. `../src/test/scala`. */
  def relativizeTo(base: os.Path, paths: Seq[String]): Seq[String] =
    paths.flatMap { p =>
      try {
        val path = os.Path(p)
        Option.when(path.startsWith(base) || path.startsWith(os.pwd))(path.relativeTo(base).toString)
      } catch case _: IllegalArgumentException => None
    }

  // what the layouts in DederInternals.pkl have, with the suffix of the version-specific directories
  private val SbtLayoutDirPattern = """^src/(?:main|test)/(?:scala(?:-(.+))?|java|resources)$""".r

  // the shared dirs, and only `src/main/scala` of a platform
  private val CrossLayoutDirPattern = (
    """^(?:(?:shared/)?src/(?:main|test)/(?:scala(?:-(.+))?|resources)|src/(?:main|test)/java""" +
      """|\.?(?:jvm|js|native)/src/(?:main|test)/scala)$"""
  ).r

  /** Directories that the layout doesn't have for this Scala version, e.g. `src/main/scala-2.x` or `jvm/src/main/java`. */
  def dirsMissingInLayout(dirs: Seq[String], layout: DederProject.DirLayout, scalaVersion: String): Seq[String] =
    if !layout.toString.toLowerCase.startsWith("sbt") then dirs
    else {
      val pattern = if layout == DederProject.DirLayout.SBT then SbtLayoutDirPattern else CrossLayoutDirPattern
      val versionSuffixes = layoutVersionSuffixes(scalaVersion)
      dirs.filterNot {
        case pattern(versionSuffix) => versionSuffix == null || versionSuffixes.contains(versionSuffix)
        case _                      => false
      }
    }

  /** The same as `sbtVersionPrefixes` in DederInternals.pkl. */
  private def layoutVersionSuffixes(scalaVersion: String): Set[String] = {
    val parts = scalaVersion.takeWhile(_ != '+').split("\\.").toSeq
    val binaryVersion = parts.take(2).mkString(".")
    val isBefore213 = parts.head == "2" && parts.lift(1).flatMap(_.toIntOption).exists(_ < 13)
    parts.indices.map(i => parts.take(i + 1).mkString(".")).toSet ++ Set(s"$binaryVersion+") ++
      Option.when(isBefore213)("2.13-")
  }

  /** The value in deder.pkl, only when it matters: when main or test has both Java and Scala sources. */
  private val PickleWriteOption = "-Ypickle-write"

  /** Without the options that sbt or its plugins add for their own build, and Deder adds for its own. */
  private[sbt] def importedScalacOptions(options: Seq[String]): Seq[String] = {
    // The option after `-Ypickle-write` is the path of a JAR in sbt's `target`. Tests have both twice: also those of main.
    val previous = Seq("") ++ options
    options.zip(previous).collect {
      case (option, previousOption)
          if previousOption != PickleWriteOption && option != PickleWriteOption && option != "-Ypickle-java" &&
            !isScalaJsBuildOption(option) =>
        option
    }
  }

  private[sbt] def compileOrder(pe: ProjectExport): Option[String] = {
    def hasBoth(configuration: ConfigurationExport) = {
      val files = configuration.sourceDirs.map(os.Path(_)).filter(os.isDir(_)).iterator.flatMap(os.walk(_)).map(_.ext) ++
        configuration.managedSources.iterator.map(os.Path(_).ext)
      val extensions = files.filter(Set("java", "scala").contains).toSet
      extensions.size == 2
    }
    Map("Mixed" -> "mixed", "ScalaThenJava" -> "scala-then-java")
      .get(pe.main.compileOrder)
      .filter(_ => hasBoth(pe.main) || hasBoth(pe.test))
  }

  def shouldRelativizeToCrossRoot(layout: DederProject.DirLayout, moduleBaseLastSegment: String): Boolean = {
    val isSbtCrossLayout = layout == DederProject.DirLayout.SBT_CROSS_FULL ||
      layout == DederProject.DirLayout.SBT_CROSS_PURE ||
      layout == DederProject.DirLayout.SBT_CROSS_DUMMY
    val isPlatformLeaf = lastIsPlatform(moduleBaseLastSegment, "jvm") ||
      lastIsPlatform(moduleBaseLastSegment, "js") ||
      lastIsPlatform(moduleBaseLastSegment, "native")
    isSbtCrossLayout && isPlatformLeaf
  }

  def detectLayout(plugins: Seq[String], projectBaseDir: String): DederProject.DirLayout = {
    val hasCrossProject = plugins.exists(p =>
      p.contains("sbt-crossproject") || p.contains("ScalaJSCrossPlugin") || p.contains("ScalaNativeCrossPlugin")
    )
    val basePath = os.Path(projectBaseDir)
    val hasSharedDir = os.exists(basePath / "shared")
    val hasDotDirs = os.exists(basePath / ".jvm") || os.exists(basePath / ".js") || os.exists(basePath / ".native")
    val hasTopLevelPlatformDirs = os.exists(basePath / "jvm") && os.exists(basePath / "js")

    if (hasCrossProject) {
      if (hasSharedDir) DederProject.DirLayout.SBT_CROSS_FULL
      else if (hasDotDirs) DederProject.DirLayout.SBT_CROSS_PURE
      else if (hasTopLevelPlatformDirs) DederProject.DirLayout.SBT_CROSS_DUMMY
      else DederProject.DirLayout.SBT
    } else if (hasDotDirs) {
      DederProject.DirLayout.SBT_CROSS_PURE
    } else {
      DederProject.DirLayout.SBT
    }
  }
}
