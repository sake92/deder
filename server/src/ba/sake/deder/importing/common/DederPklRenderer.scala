package ba.sake.deder.importing.common

import scala.annotation.tailrec
import ba.sake.deder.config.DederProject
import ba.sake.deder.core.DederGlobals

object DederPklRenderer {
  /** The `amends` of an imported deder.pkl: the Deder config package declared in PklProject. */
  val Amends: String = """amends "@deder/DederProject.pkl""""

  /** Whether this server is a release (or a release candidate), so it has a published Deder config package. */
  val IsRelease: Boolean = Option(DederGlobals.version).exists(_.matches("""\d+\.\d+\.\d+(-rc\.\d+)?"""))

  /** The version of the Deder config package for an imported project: this server's version. An early-access or local
    * server has no package of its own, so that is a guess, and the import warns about it.
    */
  val ConfigVersion: String =
    if IsRelease then DederGlobals.version
    else Option(DederGlobals.version).map(_.stripSuffix("-SNAPSHOT")).filter(_.matches("""\d+\.\d+\.\d+""")).getOrElse("0.0.0")

  /** A PklProject that depends on the Deder config package. */
  def pklProject(configVersion: String = ConfigVersion): String =
    s"""|/// The Pkl packages this project uses: the Deder config schema, and the config schemas of plugins.
        |/// Deder resolves them into PklProject.deps.json, the lock file: commit both.
        |amends "pkl:Project"
        |
        |dependencies {
        |  ["deder"] { uri = "package://sake92.github.io/deder/pkl/config@$configVersion" }
        |}
        |""".stripMargin

  private enum Builder(val pklName: String):
    case Jvm extends Builder("CreateScalaModules")
    case Js extends Builder("CreateScalaJsModules")
    case Native extends Builder("CreateScalaNativeModules")
    case Cross extends Builder("CreateCrossModules")

  // An item of a listing in deder.pkl. More than one line for a compiler option with arguments, they stay together.
  private type Item = Seq[String]

  // Listings of a template, by their name in deder.pkl
  private type Listings = Map[String, Seq[Item]]

  private val listingNames = Seq(
    "scalacOptions",
    "javacOptions",
    "sources",
    "resources",
    "deps",
    "compileOnlyDeps",
    "javacAnnotationProcessorDeps",
    "scalacPluginDeps",
    "forcedVersions",
    "jvmOptions",
    "forkEnv",
    "moduleDeps"
  )

  def render(importedBuild: DederBuild): String = {
    val build = withNeededTests(importedBuild)
    val header = Amends
    val repos = renderRepositories(build.repositories)
    val groupLookup = build.moduleGroups.map(g => g.builderVarName -> g).toMap

    val needsTpolecatImport = build.moduleGroups.exists(_.usesTpolecat)
    val needsTypelevelImport = build.moduleGroups.exists(_.usesTypelevel)

    val helperImport: Option[String] = {
      val imports = Seq(
        Option.when(needsTypelevelImport)(
          """import "@deder/DederTypelevel.pkl""""
        ),
        Option.when(needsTpolecatImport)(
          """import "@deder/DederTpolecat.pkl""""
        )
      ).flatten
      Option.when(imports.nonEmpty)(imports.mkString("\n"))
    }

    val crossGroups = build.moduleGroups.filter(g => g.crossScalaVersions.nonEmpty)
    val sharedVersionListName = Option.when(
      crossGroups.map(_.crossScalaVersions).distinct.size == 1 && crossGroups.size > 1
    )("projectScalaVersions")

    val sharedVersionsDecl = sharedVersionListName.flatMap { _ =>
      crossGroups.headOption.map { g =>
        val vs = versionsFor(g).map(v => s""""$v"""").mkString("List(", ", ", ")")
        s"local const projectScalaVersions = $vs"
      }
    }

    val allPublishes: Seq[PublishInfo] = build.moduleGroups.flatMap { g =>
      // Use all concrete modules, not just head — some modules may have publish in later concretes
      g.concreteModules.flatMap(_.module.publish).headOption
    }

    // what all modules have in common, the rest is in the modules
    val pomBase: Option[PublishInfo] = allPublishes.headOption.filter { base =>
      allPublishes.size >= 2 && allPublishes.forall { p =>
        p.organization == base.organization && p.developers == base.developers && p.licenses == base.licenses &&
        p.scmInfo == base.scmInfo
      }
    }.map { base =>
      base.copy(
        version = if allPublishes.forall(_.version == base.version) then base.version else "",
        description = base.description.filter(d => allPublishes.forall(_.description.contains(d))),
        homepage = base.homepage.filter(h => allPublishes.forall(_.homepage.contains(h))),
        versionScheme = base.versionScheme.filter(v => allPublishes.forall(_.versionScheme.contains(v)))
      )
    }

    val sharedPomBaseStr = pomBase.map(renderPublishInfoBase)

    val shared = sharedSettings(build.moduleGroups)

    val builders = build.moduleGroups
      .map { g =>
        val isCross = g.crossScalaVersions.nonEmpty
        val group = renderGroup(
          g,
          groupLookup,
          if (isCross) sharedVersionListName else None,
          pomBase,
          shared
        )
        (Seq(group) ++ renderExtraModules(g, groupLookup)).mkString("\n\n")
      }
      .mkString("\n\n")
    val modulesBlock = renderModulesBlock(build.moduleGroups, groupLookup)

    List(
      Some(header),
      helperImport,
      sharedVersionsDecl,
      sharedPomBaseStr,
      if (repos.nonEmpty) Some(repos) else None,
      Option.when(shared.nonEmpty)(shared.render),
      Some(builders),
      Some(modulesBlock)
    ).flatten.mkString("\n\n")
  }

  // ---- top-level blocks ----

  private def renderRepositories(repos: Seq[RepositoryDef]): String =
    if (repos.isEmpty) ""
    else {
      val entries = repos.map(r => s"""  new MavenRepository { url = "${r.url}" }""").mkString("\n")
      s"""repositories {\n$entries\n}"""
    }

  private def renderModulesBlock(groups: Seq[ModuleGroup], groupLookup: Map[String, ModuleGroup]): String = {
    val refs = groups.flatMap { g =>
      val extraModules = extraModulesOf(g).map((cm, extra) => extraModuleName(g, cm.platform, cm.scalaVersion, extra.name, groupLookup))
      val modules = if g.crossScalaVersions.nonEmpty then Seq(s"...${g.builderVarName}Modules")
      else if hasAllModules(g) then Seq(s"...${g.builderVarName}.all")
      else versionsFor(g).flatMap(accessors(g, _)).map(a => s"${g.builderVarName}.$a")
      modules ++ extraModules
    }
    s"""modules {\n${refs.map(r => s"  $r").mkString("\n")}\n}"""
  }

  // ---- module groups ----

  private def builderFor(g: ModuleGroup): Builder = {
    val hasJvm = platformsOf(g).contains("jvm")
    val isCrossLayout = g.layout.toString.toLowerCase.replace("_", "-").startsWith("sbt-cross")
    if !g.hasJsModule && !g.hasNativeModule then Builder.Jvm
    else if isCrossLayout || hasJvm || (g.hasJsModule && g.hasNativeModule) then Builder.Cross
    else if g.hasJsModule then Builder.Js
    else Builder.Native
  }

  private def normalizedPlatform(platform: String): String = if platform == "main" then "jvm" else platform

  private def platformsOf(g: ModuleGroup): Seq[String] = {
    val present = g.concreteModules.map(cm => normalizedPlatform(cm.platform)).toSet
    Seq("jvm", "js", "native").filter(present.contains)
  }

  /** Test modules that other modules depend on can't be left out. */
  private def withNeededTests(build: DederBuild): DederBuild = {
    val modules = build.moduleGroups.flatMap(_.concreteModules).map(_.module)
    val neededByDeps = modules
      .flatMap(m => m.moduleDeps ++ m.testModuleDeps ++ m.extraModules.flatMap(_.moduleDeps))
      .filter(_.isTest)
      .map(_.targetGroup)
    val neededByExtras = build.moduleGroups.filter(extraModulesOf(_).exists(_._2.isTest)).map(_.builderVarName)
    val needed = (neededByDeps ++ neededByExtras).toSet
    build.copy(moduleGroups = build.moduleGroups.map { g =>
      if needed.contains(g.builderVarName) then
        g.copy(concreteModules = g.concreteModules.map(cm => cm.copy(module = cm.module.copy(isTestSkipped = false))))
      else g
    })
  }

  /** Properties of the builder's result with the modules that the group has for a Scala version, without skipped tests. */
  private def accessors(g: ModuleGroup, scalaVersion: String): Seq[String] =
    platformsOf(g).flatMap { p =>
      val module = g.concreteModules.find(cm => normalizedPlatform(cm.platform) == p && cm.scalaVersion == scalaVersion)
      val (main, test) = if builderFor(g) == Builder.Cross then (p, s"${p}_test") else ("main", "test")
      module.toSeq.flatMap(cm => Seq(main) ++ Option.when(!cm.module.isTestSkipped)(test))
    }

  /** Whether the group has all modules that its builder makes. */
  private def hasAllModules(g: ModuleGroup): Boolean = {
    val modulesCount = if builderFor(g) == Builder.Cross then 6 else 2
    versionsFor(g).forall(accessors(g, _).size == modulesCount)
  }

  private def hasModule(g: ModuleGroup, platform: String, scalaVersion: String): Boolean =
    g.concreteModules.exists(cm => normalizedPlatform(cm.platform) == platform && cm.scalaVersion == scalaVersion)

  /** Modules of `m`, a platform can be missing for some of the Scala versions. */
  private def crossModulesList(g: ModuleGroup): String = {
    val lists = versionsFor(g).map { v =>
      v -> accessors(g, v).map(a => s"m.$a").mkString("List(", ", ", ")")
    }
    val default = lists.map(_._2).maxBy(_.length)
    lists.filter(_._2 != default).foldRight(default) { case ((v, list), rest) => s"""if (sv == "$v") $list else $rest""" }
  }

  private def versionsFor(g: ModuleGroup): Seq[String] =
    (g.crossScalaVersions ++ g.concreteModules.map(_.scalaVersion)).distinct

  private def renderGroup(
      g: ModuleGroup,
      groupLookup: Map[String, ModuleGroup],
      sharedVersionListName: Option[String],
      pomBase: Option[PublishInfo],
      shared: SharedSettings
  ): String = {
    val name = g.builderVarName
    val builder = builderFor(g)
    val isMultiVersion = g.crossScalaVersions.nonEmpty
    val ids =
      if !isMultiVersion then Seq(s"""id = "$name"""")
      else
        builder match {
          case Builder.Jvm    => Seq(s"""id = "$name-jvm-\\(sv)"""", s"""testId = "$name-jvm-test-\\(sv)"""")
          case Builder.Js     => Seq(s"""id = "$name-js-\\(sv)"""")
          case Builder.Native => Seq(s"""id = "$name-native-\\(sv)"""")
          case Builder.Cross  => Seq(s"""id = "$name"""")
        }
    val layout = g.layout.toString.toLowerCase.replace("_", "-")
    val lines = Seq(s"new ${builder.pklName} {", s"""  root = "${g.root}"""") ++ ids.map(i => s"  $i") ++
      Seq(s"""  layout = "$layout"""") ++
      renderTemplates(g, builder, groupLookup, pomBase, shared).map(l => if l.isEmpty then l else s"  $l")

    if isMultiVersion then {
      val versionsName = sharedVersionListName.getOrElse(s"${name}ScalaVersions")
      val versionsDecl =
        if sharedVersionListName.nonEmpty then ""
        else s"local const $versionsName = ${versionsFor(g).map(v => s""""$v"""").mkString("List(", ", ", ")")}\n\n"
      val body = lines.map(l => s"    $l").mkString("\n")
      val modules =
        if hasAllModules(g) then s"$body\n    }.get.all"
        else s"    let (m =\n$body\n    }.get)\n      ${crossModulesList(g)}"
      s"""${versionsDecl}local const ${name}Modules = $versionsName
         |  .map((sv) ->
         |$modules
         |  ).flatten()""".stripMargin
    } else s"local const $name = ${lines.mkString("\n")}\n}.get"
  }

  // ---- extra modules ----

  private def extraModulesOf(g: ModuleGroup): Seq[(ConcreteModule, ExtraModule)] =
    g.concreteModules.flatMap(cm => cm.module.extraModules.map(cm -> _))

  /** One for each platform and Scala version, groups with more of them are rare here. */
  private def extraModuleName(
      g: ModuleGroup,
      platform: String,
      scalaVersion: String,
      name: String,
      groupLookup: Map[String, ModuleGroup]
  ): String = {
    val suffix = Seq(name) ++ Option.when(builderFor(g) == Builder.Cross)(normalizedPlatform(platform)) ++
      Option.when(g.crossScalaVersions.nonEmpty)(scalaVersion)
    val fullName = (Seq(g.builderVarName) ++ suffix).mkString("_").replaceAll("[^a-zA-Z0-9_]", "_")
    if groupLookup.contains(fullName) then s"${fullName}_module" else fullName
  }

  /** Each is made from the main or test module of its project, and only has what is different there. */
  private def renderExtraModules(g: ModuleGroup, groupLookup: Map[String, ModuleGroup]): Seq[String] =
    extraModulesOf(g).map { (cm, extra) =>
      val m = cm.module
      val name = extraModuleName(g, cm.platform, cm.scalaVersion, extra.name, groupLookup)
      def refTo(isTest: Boolean) = ModuleDepRef(g.builderVarName, cm.platform, Some(cm.scalaVersion), isTest)
      // like the ids of the other modules, see renderGroup
      val id = (Seq(g.builderVarName) ++
        Option.when(builderFor(g) == Builder.Cross || g.crossScalaVersions.nonEmpty)(normalizedPlatform(cm.platform)) ++ Seq(extra.name) ++
        Option.when(g.crossScalaVersions.nonEmpty)(cm.scalaVersion)).mkString("-")

      /** Replaces a listing of the base module, or adds to it. */
      def listing(name: String, own: Seq[Item], inherited: Seq[Item]): Seq[String] =
        if own == inherited then Seq.empty
        else {
          val isNew = !own.startsWith(inherited)
          renderListing(name, Seq(cm.scalaVersion -> (if isNew then own else own.drop(inherited.size))), isMultiVersion = false, isNew)
        }
      def replaced(name: String, items: Seq[Item]) =
        renderListing(name, Seq(cm.scalaVersion -> items), isMultiVersion = false, isNew = true)
      def moduleDeps(refs: Seq[ModuleDepRef]) = refs.map(ref => Seq(renderModuleDep(ref, None, groupLookup))).distinct
      val (scalacOptions, javacOptions, jvmOptions) =
        if extra.isTest then (m.testScalacOptions.getOrElse(m.scalacOptions), m.testJavacOptions.getOrElse(m.javacOptions), m.testJvmOptions)
        else (m.scalacOptions, m.javacOptions, m.jvmOptions)
      val inheritedMainClass = if extra.isTest then None else m.mainClass
      val body = Seq(s"id = ${PklStrings.literal(id)}") ++
        Option.when(extra.mainClass != inheritedMainClass)(s"mainClass = ${mainClassValue(extra.mainClass)}") ++
        Option.when(extra.isTest && g.root != "." && normalizedPlatform(cm.platform) == "jvm" && extra.testsRunInProjectRoot != testsRunInProjectRoot(g))(
          renderTestWorkingDir(extra.testsRunInProjectRoot)
        ) ++
        listing("scalacOptions", optionItems(extra.scalacOptions), optionItems(scalacOptions)) ++
        listing("javacOptions", optionItems(extra.javacOptions), optionItems(javacOptions)) ++
        replaced("sources", extra.sources.map(quoted)) ++
        replaced("resources", extra.resources.map(quoted)) ++
        replaced("deps", extra.deps.map(d => quoted(d.formatted)).distinct) ++
        listing("jvmOptions", optionItems(extra.jvmOptions), optionItems(jvmOptions)) ++
        listing("forkEnv", envItems(extra.forkEnv), envItems(if extra.isTest then m.testForkEnv else m.forkEnv)) ++
        replaced("moduleDeps", moduleDeps(extra.moduleDeps)) ++
        Option.when(!extra.isTest && m.isPublished)("publish = false") ++
        Option.when(!extra.isTest && m.publish.nonEmpty)("pomSettings = null")
      (Seq(s"local const $name = (${renderModuleDep(refTo(extra.isTest), None, groupLookup)}) {") ++ body.map(l => s"  $l") ++ Seq("}"))
        .mkString("\n")
    }

  private def mainClassValue(mainClass: Option[String]): String = mainClass.fold("null")(PklStrings.literal)

  /** The main template has everything, or what is missing in the convention preset. The other templates are made from it
    * (`asTest()`, `asJs()`...) and only override what is different in them, for any of the Scala versions.
    */
  private def renderTemplates(
      g: ModuleGroup,
      builder: Builder,
      groupLookup: Map[String, ModuleGroup],
      pomBase: Option[PublishInfo],
      shared: SharedSettings
  ): Seq[String] = {
    val versions = versionsFor(g)
    val isMultiVersion = g.crossScalaVersions.nonEmpty

    def moduleOf(version: String, platform: String): Option[ModuleDef] =
      g.concreteModules
        .find(cm => cm.scalaVersion == version && normalizedPlatform(cm.platform) == platform)
        .map(_.module)
    val mainModules = versions.map { v =>
      v -> Seq("jvm", "js", "native").flatMap(moduleOf(v, _)).headOption
        .getOrElse(throw IllegalStateException(s"No modules for Scala $v in ${g.builderVarName}"))
    }.toMap

    def moduleDeps(refs: Seq[ModuleDepRef], version: String): Seq[Item] =
      refs.map(ref => Seq(renderModuleDep(ref, Option.when(isMultiVersion)(version), groupLookup))).distinct

    def mainListings(m: ModuleDef, refs: Seq[ModuleDepRef], version: String): Listings =
      ownListings(m) ++ Map("moduleDeps" -> moduleDeps(refs, version))

    /** What tests have on their own, instead of what `asTest()` takes from the main module. */
    def testListings(m: ModuleDef, refs: Seq[ModuleDepRef], main: Listings, version: String): Listings =
      main ++ Map(
        "scalacOptions" -> m.testScalacOptions.fold(main("scalacOptions"))(optionItems),
        "javacOptions" -> m.testJavacOptions.fold(main("javacOptions"))(optionItems),
        "sources" -> m.testSources.map(quoted),
        "resources" -> m.testResources.map(quoted),
        "deps" -> m.testDeps.map(d => quoted(d.formatted)),
        "jvmOptions" -> optionItems(m.testJvmOptions),
        "forkEnv" -> envItems(m.testForkEnv),
        "scalacPluginDeps" -> (main("scalacPluginDeps") ++ m.testScalacPluginDeps.map(d => quoted(d.formatted))),
        "moduleDeps" -> moduleDeps(refs, version)
      )

    // asTest() leaves out these
    def inheritedByTest(main: Listings): Listings = main ++ Map("deps" -> Seq.empty, "moduleDeps" -> Seq.empty)

    def renderOverrides(own: Map[String, Listings], inherited: Map[String, Listings]): Seq[String] =
      listingNames.flatMap { name =>
        val added = versions.map(v => v -> own(v)(name).filterNot(inherited(v)(name).contains))
        // items of a listing can't be removed, only the whole listing can be replaced
        val isNew = versions.exists(v => !inherited(v)(name).forall(own(v)(name).contains))
        renderListing(name, if isNew then versions.map(v => v -> own(v)(name)) else added, isMultiVersion, isNew)
      }

    def renderTemplate(property: String, base: String, body: Seq[String]): Seq[String] =
      if body.isEmpty then Seq(s"$property = ($base) {}")
      else Seq(s"$property = ($base) {") ++ body.map(l => s"  $l") ++ Seq("}")

    /** A property whose value can be different for each Scala version. */
    def perVersion(property: String, valueByVersion: Seq[(String, String)]): Option[String] =
      valueByVersion.map(_._2).distinct match {
        case Seq()       => None
        case Seq(single) => Some(s"$property = $single")
        case _ =>
          Some(s"$property = " + valueByVersion.init.foldRight(valueByVersion.last._2) { case ((sv, value), rest) =>
            s"""if (sv == "$sv") $value else $rest"""
          })
      }

    def platformProperties(platform: String): Seq[String] = {
      val modules = versions.flatMap(v => moduleOf(v, platform).map(v -> _))
      val platformVersions = modules.map { (v, m) =>
        val version = if platform == "js" then m.scalaJsVersion else m.scalaNativeVersion
        v -> version.fold(
          throw IllegalStateException(s"Missing the version of the $platform platform in ${g.builderVarName} for Scala $v")
        )(version => s"\"$version\"")
      }
      val versionLine = perVersion(if platform == "js" then "scalaJsVersion" else "scalaNativeVersion", platformVersions)
      val defaults = modules.flatMap(_._2.platformProperties).map(p => p.name -> p.default).distinct
      versionLine.toSeq ++ defaults.flatMap { (name, default) =>
        val values = modules.map((v, m) => v -> m.platformProperties.find(_.name == name).fold(default)(_.value))
        if values.forall(_._2 == default) then None else perVersion(name, values)
      }
    }

    /** In `inherited`, modules have the main class of the template that this one is made from. */
    def mainClassLine(own: Seq[(String, ModuleDef)], inherited: String => Option[String]): Option[String] =
      Option.when(own.exists((v, m) => m.mainClass != inherited(v)))(own.map((v, m) => v -> mainClassValue(m.mainClass)))
        .flatMap(perVersion("mainClass", _))

    val main = versions.map(v => v -> mainListings(mainModules(v), mainModules(v).moduleDeps, v)).toMap
    val preset = presetOf(g)
    val sharedTemplate = shared.templateOf(g)
    val scalaVersionLine = if isMultiVersion then "scalaVersion = sv" else s"""scalaVersion = "${versions.head}""""
    val publishLines = mainModules.values.map(_.publish).toSeq.distinct match {
      case Seq(Some(p)) =>
        Option.when(mainModules.values.forall(_.isPublished))("publish = true") ++
          renderPublishInfo(p, indent = 0, pomBase).linesIterator
      case _ => Seq.empty
    }
    val manifestLine = mainModules.values.map(_.automaticModuleName).toSeq.distinct match {
      case Seq(Some(name)) => Some(s"manifest { mainAttributes { [\"Automatic-Module-Name\"] = ${PklStrings.literal(name)} } }")
      case _               => None
    }
    val semanticdbLine = Option.when(mainModules.values.exists(_.semanticdbEnabled))("semanticdbEnabled = true")
    val zincOptionsLine = Option.when(mainModules.values.exists(_.pipelining))(PipeliningLine)
    // both are the same directory for a module in the project root
    val testWorkingDirLine =
      if g.root == "." || !platformsOf(g).contains("jvm") then None
      else {
        val isInProjectRoot = testsRunInProjectRoot(g)
        Option.when(isInProjectRoot != sharedTemplate.exists(_.testsRunInProjectRoot))(renderTestWorkingDir(isInProjectRoot))
      }
    val compileOrderLine = Option
      .when(mainModules.values.exists(_.compileOrder.nonEmpty)) {
        perVersion("compileOrder", versions.map(v => v -> s"\"${mainModules(v).compileOrder.getOrElse("java-then-scala")}\""))
      }
      .flatten
    val platformLines = builder match {
      case Builder.Js     => platformProperties("js")
      case Builder.Native => platformProperties("native")
      case _              => Seq.empty
    }
    val mainBase = sharedTemplate.fold(templateBase(g))(t => s"(${t.name})")
    val mainTemplate = Seq(s"template = $mainBase {") ++
      (Option.when(sharedTemplate.isEmpty)(scalaVersionLine) ++ platformLines ++
        semanticdbLine.filterNot(_ => sharedTemplate.exists(_.semanticdbEnabled)) ++
        zincOptionsLine.filterNot(_ => sharedTemplate.exists(_.pipelining)) ++ compileOrderLine ++ testWorkingDirLine ++
        mainClassLine(versions.map(v => v -> mainModules(v)), _ => None) ++
        listingNames.flatMap { name =>
          val items = versions.map(v => v -> main(v)(name))
          val conflicts = preset.exists(p => name == "scalacOptions" && items.exists((v, is) => p.conflictsWith(v, is)))
          val missing = items.map((v, is) => v -> preset.fold(is)(_.missing(name, v, is)).distinct)
          val inherited = sharedTemplate.fold(Seq.empty)(_.listings.getOrElse(name, Seq.empty))
          val isNew = conflicts || !missing.forall(_._2.startsWith(inherited))
          val own = if isNew then items else missing.map((v, is) => v -> is.drop(inherited.size))
          renderListing(name, own, isMultiVersion, isNew)
        } ++ manifestLine ++ publishLines).map(l => s"  $l") ++ Seq("}")

    val testTemplate = {
      val tests = versions.map { v =>
        v -> testListings(mainModules(v), mainModules(v).testModuleDeps, main(v), v)
      }.toMap
      // a default for projects that don't have tests yet
      val withDeps =
        if tests.values.exists(_("deps").nonEmpty) || builder == Builder.Js || builder == Builder.Native then tests
        else tests.view.mapValues(_ ++ Map("deps" -> Seq(quoted("org.scalameta::munit:1.3.6")))).toMap
      val withSharedDeps = withDeps.view.mapValues(ls => ls ++ Map("deps" -> shared.testDepsOf(g, ls("deps")))).toMap
      renderTemplate("testTemplate", "template.asTest()", renderOverrides(withSharedDeps, main.view.mapValues(inheritedByTest).toMap))
    }

    val platformTemplates = if builder != Builder.Cross then Seq.empty else platformsOf(g).filter(_ != "jvm").flatMap { platform =>
      // when a platform is missing for a Scala version, it is the same as the main template
      def refsOf(m: ModuleDef, of: ModuleDef => Seq[ModuleDepRef], version: String) =
        if of(m).nonEmpty then of(m) else remapModuleDepsToPlatform(of(mainModules(version)), platform, groupLookup)
      val platformMain = versions.map { v =>
        v -> moduleOf(v, platform).fold(main(v))(m => mainListings(m, refsOf(m, _.moduleDeps, v), v))
      }.toMap
      val platformTest = versions.map { v =>
        val m = moduleOf(v, platform).getOrElse(mainModules(v))
        v -> testListings(m, refsOf(m, _.testModuleDeps, v), platformMain(v), v)
      }.toMap
      val conversion = if platform == "js" then "asJs()" else "asNative()"
      renderTemplate(
        s"${platform}Template",
        s"template.$conversion",
        platformProperties(platform) ++
          mainClassLine(versions.map(v => v -> moduleOf(v, platform).getOrElse(mainModules(v))), v => mainModules(v).mainClass) ++
          renderOverrides(platformMain, main)
      ) ++ renderTemplate(
        s"${platform}TestTemplate",
        s"${platform}Template.asTest()",
        renderOverrides(platformTest, platformMain.view.mapValues(inheritedByTest).toMap)
      )
    }

    mainTemplate ++ testTemplate ++ platformTemplates
  }

  /** The listings of a main module, without its module dependencies. */
  private def ownListings(m: ModuleDef): Listings = Map(
    "scalacOptions" -> optionItems(m.scalacOptions),
    "javacOptions" -> optionItems(m.javacOptions),
    "sources" -> m.sources.map(quoted),
    "resources" -> m.resources.map(quoted),
    "deps" -> m.deps.map(d => quoted(d.formatted)),
    "compileOnlyDeps" -> m.compileOnlyDeps.map(d => quoted(d.formatted)),
    "javacAnnotationProcessorDeps" -> m.annotationProcessorDeps.map(d => quoted(d.formatted)),
    "scalacPluginDeps" -> m.scalacPluginDeps.map(d => quoted(d.formatted)),
    "forcedVersions" -> m.forcedVersions.map(d => quoted(d.formatted)),
    "jvmOptions" -> optionItems(m.jvmOptions),
    "forkEnv" -> envItems(m.forkEnv)
  )

  private def testsRunInProjectRoot(g: ModuleGroup): Boolean =
    g.concreteModules.filter(cm => normalizedPlatform(cm.platform) == "jvm").forall(_.module.testsRunInProjectRoot)

  private def renderTestWorkingDir(isInProjectRoot: Boolean): String =
    s"""testWorkingDir = "${if isInProjectRoot then "project" else "module"}""""

  private def presetOf(g: ModuleGroup): Option[Preset] =
    Option.when(g.usesTypelevel || g.usesTpolecat)(Preset(g.usesTypelevel))

  /** What the main template of a group is made from, if it isn't a shared one. */
  private def templateBase(g: ModuleGroup): String = {
    val (moduleClass, conversion) = builderFor(g) match {
      case Builder.Js     => ("ScalaJsModule", ".asJs()")
      case Builder.Native => ("ScalaNativeModule", ".asNative()")
      case _              => ("ScalaModule", "")
    }
    presetOf(g) match {
      case Some(p) => s"(${p.template(if g.crossScalaVersions.nonEmpty then None else versionsFor(g).headOption)}$conversion)"
      case None    => s"new $moduleClass"
    }
  }

  private val PipeliningLine = "zincOptions { pipelining = true }"

  // ---- settings shared by module groups ----

  /** A template for the module groups with the same base and Scala version. */
  private case class SharedTemplate(
      name: String,
      base: String,
      scalaVersion: String,
      semanticdbEnabled: Boolean,
      pipelining: Boolean,
      testsRunInProjectRoot: Boolean,
      listings: Listings,
      groupNames: Set[String]
  )

  private case class SharedSettings(templates: Seq[SharedTemplate], testDepsName: String, testDeps: Seq[Item]) {
    def nonEmpty: Boolean = templates.nonEmpty || testDeps.nonEmpty

    def templateOf(g: ModuleGroup): Option[SharedTemplate] = templates.find(_.groupNames.contains(g.builderVarName))

    def testDepsOf(g: ModuleGroup, deps: Seq[Item]): Seq[Item] =
      if testDeps.nonEmpty && g.crossScalaVersions.isEmpty && deps.distinct.startsWith(testDeps)
      then Seq(Seq(s"...$testDepsName")) ++ deps.distinct.drop(testDeps.size)
      else deps

    def render: String = {
      val renderedTemplates = templates.map { t =>
        val body = Seq(s"""scalaVersion = "${t.scalaVersion}"""") ++ Option.when(t.semanticdbEnabled)("semanticdbEnabled = true") ++
          Option.when(t.pipelining)(PipeliningLine) ++
          Option.when(t.testsRunInProjectRoot)(renderTestWorkingDir(isInProjectRoot = true)) ++
          listingNames.flatMap(name =>
            renderListing(name, Seq(t.scalaVersion -> t.listings.getOrElse(name, Seq.empty)), isMultiVersion = false, isNew = false)
          )
        (Seq(s"local const ${t.name} = ${t.base} {") ++ body.map(l => s"  $l") ++ Seq("}")).mkString("\n")
      }
      val renderedTestDeps = Option.when(testDeps.nonEmpty) {
        (Seq(s"local const $testDepsName: Listing<String> = new {") ++ testDeps.flatten.map(l => s"  $l") ++ Seq("}")).mkString("\n")
      }
      (renderedTemplates ++ renderedTestDeps).mkString("\n\n")
    }
  }

  /** Settings that many groups repeat, for groups with one Scala version. */
  private def sharedSettings(groups: Seq[ModuleGroup]): SharedSettings = {
    val candidates = groups.filter(_.crossScalaVersions.isEmpty)
    val groupNames = groups.map(_.builderVarName).toSet
    def mainModule(g: ModuleGroup): ModuleDef =
      Seq("jvm", "js", "native").flatMap(p => g.concreteModules.find(cm => normalizedPlatform(cm.platform) == p)).head.module
    def names(prefix: String) =
      Iterator.from(1).map(i => if i == 1 then prefix else s"$prefix$i").filterNot(groupNames.contains)

    val templates = candidates.groupBy(g => (templateBase(g), mainModule(g).scalaVersion)).toSeq
      .sortBy((_, gs) => candidates.indexOf(gs.head))
      .flatMap { case ((base, scalaVersion), gs) =>
        val listingsByGroup = gs.map { g =>
          ownListings(mainModule(g)).map((name, items) =>
            name -> presetOf(g).fold(items)(_.missing(name, scalaVersion, items)).distinct
          )
        }
        val shared = listingNames.flatMap { name =>
          val (prefix, savedLines) = SharedListings.commonPrefix(listingsByGroup.map(_.getOrElse(name, Seq.empty)))(_.size)
          Option.when(prefix.nonEmpty)((name, prefix, savedLines))
        }
        Option.when(shared.map(_._3).sum >= SharedListings.MinSavedLines)(
          (base, scalaVersion, gs, shared.map((name, prefix, _) => name -> prefix).toMap)
        )
      }
      .zip(names("commonTemplate"))
      .map { case ((base, scalaVersion, gs, listings), name) =>
        SharedTemplate(
          name,
          base,
          scalaVersion,
          semanticdbEnabled = gs.forall(mainModule(_).semanticdbEnabled),
          pipelining = gs.forall(mainModule(_).pipelining),
          // what most of them have
          testsRunInProjectRoot = {
            val (inProjectRoot, inModuleRoot) =
              gs.filter(g => g.root != "." && platformsOf(g).contains("jvm")).partition(testsRunInProjectRoot)
            inProjectRoot.size > inModuleRoot.size
          },
          listings,
          gs.map(_.builderVarName).toSet
        )
      }
    val (testDeps, savedLines) = SharedListings.commonPrefix(candidates.map(mainModule(_).testDeps.map(d => quoted(d.formatted)).distinct))(_.size)
    SharedSettings(templates, names("commonTestDeps").next(), if savedLines >= SharedListings.MinSavedLines then testDeps else Seq.empty)
  }

  /** Items that all Scala versions have, then the rest in a `when`, shared by versions that have the same ones.
    *
    * Dependencies that a version has before the common ones stay before them: when two JARs have the same class, the
    * first one is used. E.g. Scala.js has its own `org.junit.Test`, which must come before the one in `junit`.
    *
    * @param isNew
    *   whether to replace the items of the template it amends, instead of adding to them
    */
  private def renderListing(
      name: String,
      itemsByVersion: Seq[(String, Seq[Item])],
      isMultiVersion: Boolean,
      isNew: Boolean
  ): Seq[String] = {
    val body =
      if name == "scalacOptions" || name == "javacOptions" then optionsBody(itemsByVersion, isMultiVersion)
      else {
        val common = itemsByVersion.head._2.distinct.filter(i => itemsByVersion.forall(_._2.contains(i)))
        val (first, rest) = itemsByVersion.map { (version, items) =>
          val (before, after) =
            if name == "deps" && common.nonEmpty then items.distinct.span(i => !common.contains(i)) else (Seq.empty, items.distinct)
          (version -> before, version -> after.filterNot(common.contains))
        }.unzip
        renderBlocks(versionBlocks(first) ++ Seq(VersionBlock(itemsByVersion.map(_._1), common)) ++ versionBlocks(rest), itemsByVersion, isMultiVersion)
      }
    val newObject = if name == "forkEnv" then "new Mapping" else "new Listing"
    if body.isEmpty then { if isNew then Seq(s"$name = $newObject {}") else Seq.empty }
    else Seq(if isNew then s"$name = $newObject {" else s"$name {") ++
        (if isNew then SharedListings.replacing(name, body) else body).map(l => s"  $l") ++ Seq("}")
  }

  /** Items that only `versions` have. */
  private case class VersionBlock(versions: Seq[String], items: Seq[Item])

  /** Versions with the same items share a block. */
  private def versionBlocks(itemsByVersion: Seq[(String, Seq[Item])]): Seq[VersionBlock] =
    itemsByVersion.map(_._2).distinct.filter(_.nonEmpty).map { items =>
      VersionBlock(itemsByVersion.collect { case (version, `items`) => version }, items)
    }

  private def renderBlocks(blocks: Seq[VersionBlock], itemsByVersion: Seq[(String, Seq[Item])], isMultiVersion: Boolean): Seq[String] = {
    val allVersions = itemsByVersion.map(_._1)
    blocks.filter(_.items.nonEmpty).flatMap { block =>
      val lines = block.items.flatten
      if isMultiVersion && block.versions != allVersions then
        Seq(s"when (${versionsCondition(block.versions, allVersions)}) {") ++ lines.map(l => s"  $l") ++ Seq("}")
      else lines
    }
  }

  /** The order of compiler options can change what they do, e.g. `-Wconf` and `-Xfatal-warnings` in Scala 2.12, so each
    * version keeps its order. Only options that don't affect others can move, to need fewer blocks.
    */
  private def optionsBody(allItemsByVersion: Seq[(String, Seq[Item])], isMultiVersion: Boolean): Seq[String] = {
    val itemsByVersion = allItemsByVersion.map((v, items) => v -> items.distinct)
    val versions = itemsByVersion.map(_._1)
    // the last one wins if there are more, e.g. `-release 8` and `-release 11`
    def isRepeated(item: Item) = itemsByVersion.exists(_._2.count(_.head == item.head) > 1)
    def canMove(item: Item) = versions.size > 1 && MovableOptions.exists(item.head.stripPrefix("\"").startsWith) && !isRepeated(item)
    val ordered = itemsByVersion.map((v, items) => v -> items.filterNot(canMove))
    val common = ordered.map(_._2).reduce(longestCommonSubsequence)
    val (blocks, rest) = common.foldLeft((Seq.empty[VersionBlock], ordered)) { case ((blocks, remaining), item) =>
      val before = remaining.map((v, items) => v -> items.takeWhile(_ != item))
      val after = remaining.map((v, items) => v -> items.dropWhile(_ != item).drop(1))
      (blocks ++ versionBlocks(before) ++ Seq(VersionBlock(versions, Seq(item))), after)
    }
    val movable = itemsByVersion.flatMap(_._2).distinct.filter(canMove)
    val movableBlocks = movable
      .groupBy(item => itemsByVersion.collect { case (v, items) if items.contains(item) => v })
      .toSeq
      .sortBy((_, items) => movable.indexOf(items.head))
    val withMovable = movableBlocks.foldLeft(blocks ++ versionBlocks(rest)) { case (all, (vs, items)) =>
      all.indexWhere(_.versions == vs) match {
        case -1 => if vs == versions then Seq(VersionBlock(vs, items)) ++ all else all ++ Seq(VersionBlock(vs, items))
        case i  => all.updated(i, VersionBlock(vs, items ++ all(i).items))
      }
    }
    renderBlocks(withMovable, itemsByVersion, isMultiVersion)
  }

  // they don't enable or change warnings, and don't depend on other options
  private val MovableOptions = Seq("-release", "-encoding", "-language:", "-java-output-version", "-target", "-source", "-Xmax-inlines")

  private def longestCommonSubsequence(a: Seq[Item], b: Seq[Item]): Seq[Item] = {
    val (as, bs) = (a.toIndexedSeq, b.toIndexedSeq)
    // lengths for as.drop(i) and bs.drop(j)
    val lengths = Array.ofDim[Int](as.size + 1, bs.size + 1)
    for i <- as.indices.reverse; j <- bs.indices.reverse do
      lengths(i)(j) =
        if as(i) == bs(j) then lengths(i + 1)(j + 1) + 1 else lengths(i + 1)(j).max(lengths(i)(j + 1))
    @tailrec
    def collect(i: Int, j: Int, found: Seq[Item]): Seq[Item] =
      if i == as.size || j == bs.size then found
      else if as(i) == bs(j) then collect(i + 1, j + 1, found ++ Seq(as(i)))
      else if lengths(i + 1)(j) >= lengths(i)(j + 1) then collect(i + 1, j, found)
      else collect(i, j + 1, found)
    collect(0, 0, Seq.empty)
  }

  /** True for `versions`, out of `allVersions`. */
  private def versionsCondition(versions: Seq[String], allVersions: Seq[String]): String = {
    val major = versions.head.takeWhile(_ != '.')
    if versions.size > 1 && versions == allVersions.filter(_.startsWith(s"$major.")) then s"""sv.startsWith("$major.")"""
    else versions.map(v => s"""sv == "$v"""").mkString(" || ")
  }

  private def quoted(value: String): Item = Seq(PklStrings.literal(value))

  /** Entries of a mapping. */
  private def envItems(env: Map[String, String]): Seq[Item] =
    env.toSeq.sortBy(_._1).map((name, value) => Seq(s"[${PklStrings.literal(name)}] = ${PklStrings.literal(value)}"))

  /** Compiler options, together with their arguments, e.g. `-release` and `8`. */
  private def optionItems(options: Seq[String]): Seq[Item] =
    options
      .foldLeft(Seq.empty[Item]) { (items, option) =>
        if option.startsWith("-") || items.isEmpty then items ++ Seq(quoted(option))
        else items.init ++ Seq(items.last ++ quoted(option))
      }
      .distinct

  // ---- convention presets ----

  /** The templates in DederTypelevel.pkl or DederTpolecat.pkl.
    *
    * sbt-typelevel makes warnings fatal in CI, as its templates do. sbt-tpolecat doesn't look at `CI`, so its templates
    * are the ones without fatal warnings: if the sbt build has them, they are in its own options.
    */
  private class Preset(isTypelevel: Boolean) {

    /** @param scalaVersion
      *   None for `sv`
      */
    def template(scalaVersion: Option[String]): String = {
      val module = if isTypelevel then "DederTypelevel" else "DederTpolecat"
      scalaVersion match {
        case None => s"$module.${if isTypelevel then "forVersion" else "devForVersion"}(sv)"
        case Some(v) =>
          val versionKey = if v.startsWith("3") then "3" else v.split("\\.").take(2).mkString
          if isTypelevel then s"$module.typelevelScala$versionKey" else s"$module.tpolecatScala${versionKey}Dev"
      }
    }

    private def scalacOptions(scalaVersion: String): Seq[Item] = optionItems(
      if isTypelevel then TemplateOptionsReader.typelevelScalacOptions(scalaVersion)
      else TemplateOptionsReader.tpolecatScalacOptions(scalaVersion)
    )

    private val javacOptions = optionItems(if isTypelevel then Seq("-encoding", "utf8", "-Xlint:all") else Seq.empty)

    // in the Scala 2 templates
    private val pluginNames = if isTypelevel then Seq("better-monadic-for", "kind-projector") else Seq.empty

    /** Items that the preset doesn't have already. */
    def missing(listing: String, scalaVersion: String, items: Seq[Item]): Seq[Item] = {
      def without(presetItems: Seq[Item]) = {
        val existing = presetItems.map(normalized).toSet
        items.filterNot(i => existing.contains(normalized(i)))
      }
      listing match {
        case "scalacOptions" => without(scalacOptions(scalaVersion))
        case "javacOptions"  => without(javacOptions)
        case "scalacPluginDeps" if scalaVersion.startsWith("2") =>
          items.filterNot(i => pluginNames.exists(name => i.head.contains(s":$name:")))
        case _ => items
      }
    }

    /** Whether an option has another value in the preset. The preset can't know everything the sbt plugin does, e.g.
      * sbt-typelevel sets `-Ykind-projector:underscores` only in builds without Scala 2.
      */
    def conflictsWith(scalaVersion: String, items: Seq[Item]): Boolean = {
      val own = items.map(normalized)
      scalacOptions(scalaVersion).map(normalized).filterNot(own.contains).exists { presetItem =>
        optionName(presetItem).exists(name => own.exists(i => optionName(i).contains(name)))
      }
    }

    private def normalized(item: Item): Item =
      if item.head == "\"-encoding\"" then item.map(_.toLowerCase.replace("utf-8", "utf8")) else item

    /** None for options that can have more values, e.g. warnings. `-X` and `-Y` are left out because options move from
      * one to the other between Scala versions.
      */
    private def optionName(item: Item): Option[String] = {
      val name = item.head.replace("\"", "").takeWhile(_ != ':')
      val isAccumulated =
        name.startsWith("-W") || name.startsWith("-Ywarn") || Set("-Xlint", "-language", "-opt", "-P").contains(name)
      Option.when(!isAccumulated)(name.replaceFirst("^-[XY]", "-"))
    }
  }

  // ---- module dependencies ----

  private def remapModuleDepsToPlatform(
      deps: Seq[ModuleDepRef],
      targetPlatform: String,
      groupLookup: Map[String, ModuleGroup]
  ): Seq[ModuleDepRef] =
    deps.map { ref =>
      val exists = groupLookup.get(ref.targetGroup).exists { g =>
        platformsOf(g).contains(targetPlatform) && ref.targetScalaVersion.forall(hasModule(g, targetPlatform, _))
      }
      if exists then
        ref.copy(targetPlatform = targetPlatform)
      else ref
    }.distinct

  /** @param ownerVersion
    *   Scala version of the module that has the dependency, if it has more of them (`sv`)
    */
  private def renderModuleDep(
      ref: ModuleDepRef,
      ownerVersion: Option[String],
      groupLookup: Map[String, ModuleGroup]
  ): String = {
    val name = ref.targetGroup
    val platform = normalizedPlatform(ref.targetPlatform)
    // unknown targets are treated as if they had one Scala version
    val target = groupLookup.get(name)
    val builder = target.fold(Builder.Jvm)(builderFor)
    val extraModule = for
      extra <- ref.extraModule
      group <- target
      version <- ref.targetScalaVersion.orElse(ownerVersion).orElse(versionsFor(group).headOption)
    yield extraModuleName(group, platform, version, extra, groupLookup)
    if extraModule.nonEmpty then extraModule.mkString
    else if target.forall(_.crossScalaVersions.isEmpty) then {
      if builder == Builder.Cross then s"$name.$platform${if ref.isTest then "_test" else ""}"
      else s"$name.${if ref.isTest then "test" else "main"}"
    } else {
      val version = ref.targetScalaVersion.orElse(ownerVersion) match {
        case v if v == ownerVersion => ownerVersion.fold("")(_ => "\\(sv)")
        case v                      => v.getOrElse("")
      }
      // see the ids in renderGroup
      val id = builder match {
        case Builder.Js | Builder.Native => s"$name-$platform-$version${if ref.isTest then "-test" else ""}"
        case _                           => s"$name-$platform${if ref.isTest then "-test" else ""}-$version"
      }
      s"""${name}Modules.find((m) -> m.id == "$id")"""
    }
  }

  // ---- publishing ----

  private def renderPublishInfoBase(p: PublishInfo): String = {
    val inner = "  "
    val inner2 = "    "

    val lines = Seq.newBuilder[String]
    lines += "local const basePomSettings = new PomSettings {"
    lines += s"${inner}groupId = \"${p.organization}\""
    p.description.foreach(d => lines += s"${inner}description = ${PklStrings.literal(d)}")
    p.homepage.foreach(h => lines += s"""${inner}url = "$h"""")
    if p.version.nonEmpty then lines += s"""${inner}version = "${p.version}""""
    p.versionScheme.foreach(v => lines += s"""${inner}versionScheme = "$v"""")
    if (p.developers.nonEmpty) {
      val devs = p.developers
        .map(d => s"$inner2${d.pkl}")
        .mkString("\n")
      lines += s"${inner}developers {"
      lines += devs
      lines += s"${inner}}"
    }
    if (p.licenses.nonEmpty) {
      val lics =
        p.licenses.map(l => s"""${inner2}new PomLicense { name = ${PklStrings.literal(l.name)}; url = "${l.url}" }""").mkString("\n")
      lines += s"${inner}licenses {"
      lines += lics
      lines += s"${inner}}"
    }
    p.scmInfo.foreach { scm =>
      lines += s"${inner}scm {"
      lines += s"""${inner2}url = "${scm.browseUrl}""""
      lines += s"""${inner2}connection = "${scm.connection}""""
      scm.devConnection.foreach(dc => lines += s"""${inner2}developerConnection = "$dc"""")
      lines += s"${inner}}"
    }
    lines += "}"
    lines.result().mkString("\n")
  }

  private def renderPublishInfo(p: PublishInfo, indent: Int, base: Option[PublishInfo]): String = {
    val spaces = " " * indent
    val inner = " " * (indent + 2)
    if (base.nonEmpty) {
      val lines = Seq.newBuilder[String]
      lines += s"${spaces}pomSettings = (basePomSettings) {"
      lines += s"${inner}artifactId = \"${p.artifactName}\""
      if (p.version.nonEmpty && !base.exists(_.version == p.version)) {
        lines += s"${inner}version = \"${p.version}\""
      }
      p.description.filterNot(d => base.exists(_.description.contains(d))).foreach(d => lines += s"${inner}description = ${PklStrings.literal(d)}")
      p.homepage.filterNot(h => base.exists(_.homepage.contains(h))).foreach(h => lines += s"""${inner}url = "$h"""")
      p.versionScheme
        .filterNot(v => base.exists(_.versionScheme.contains(v)))
        .foreach(v => lines += s"""${inner}versionScheme = "$v"""")
      lines += s"$spaces}"
      lines.result().mkString("\n")
    } else {
      val inner2 = " " * (indent + 4)
      val lines = Seq.newBuilder[String]
      lines += s"${spaces}pomSettings {"
      lines += s"${inner}groupId = \"${p.organization}\""
      lines += s"${inner}artifactId = \"${p.artifactName}\""
      p.description.foreach(d => lines += s"${inner}description = ${PklStrings.literal(d)}")
      p.homepage.foreach(h => lines += s"""${inner}url = "$h"""")
      if (p.developers.nonEmpty) {
        val devs = p.developers
          .map(d => s"$inner2${d.pkl}")
          .mkString("\n")
        lines += s"${inner}developers {"
        lines += devs
        lines += s"${inner}}"
      }
      if (p.licenses.nonEmpty) {
        val lics =
          p.licenses.map(l => s"""${inner2}new PomLicense { name = ${PklStrings.literal(l.name)}; url = "${l.url}" }""").mkString("\n")
        lines += s"${inner}licenses {"
        lines += lics
        lines += s"${inner}}"
      }
      p.scmInfo.foreach { scm =>
        lines += s"${inner}scm {"
        lines += s"""${inner2}url = "${scm.browseUrl}""""
        lines += s"""${inner2}connection = "${scm.connection}""""
        scm.devConnection.foreach(dc => lines += s"""${inner2}developerConnection = "$dc"""")
        lines += s"${inner}}"
      }
      if (p.version.nonEmpty) {
        lines += s"""${inner}version = "${p.version}""""
      }
      p.versionScheme.foreach(v => lines += s"""${inner}versionScheme = "$v"""")
      lines += s"$spaces}"
      lines.result().mkString("\n")
    }
  }
}
