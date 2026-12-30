package ba.sake.deder.importing.common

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
    "moduleDeps"
  )

  def render(build: DederBuild): String = {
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

    val hasSharedPomBase: Boolean = allPublishes.size >= 2 && {
      val base = allPublishes.head
      allPublishes.tail.forall { p =>
        p.organization == base.organization &&
        p.developers == base.developers &&
        p.licenses == base.licenses
      }
    }

    val sharedPomBaseStr = Option.when(hasSharedPomBase)(renderPublishInfoBase(allPublishes.head))

    val builders = build.moduleGroups
      .map { g =>
        val isCross = g.crossScalaVersions.nonEmpty
        renderGroup(
          g,
          groupLookup,
          if (isCross) sharedVersionListName else None,
          hasSharedPomBase
        )
      }
      .mkString("\n\n")
    val modulesBlock = renderModulesBlock(build.moduleGroups)

    List(
      Some(header),
      helperImport,
      sharedVersionsDecl,
      sharedPomBaseStr,
      if (repos.nonEmpty) Some(repos) else None,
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

  private def renderModulesBlock(groups: Seq[ModuleGroup]): String = {
    val refs = groups.flatMap { g =>
      if g.crossScalaVersions.nonEmpty then Seq(s"...${g.builderVarName}Modules")
      else if builderFor(g) != Builder.Cross || hasAllPlatforms(g) then Seq(s"...${g.builderVarName}.all")
      else crossAccessors(g).map(a => s"${g.builderVarName}.$a")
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

  private def hasAllPlatforms(g: ModuleGroup): Boolean = platformsOf(g).size == 3

  /** Properties of the Pkl class `CrossModules` that the group has, the rest would be made up modules. */
  private def crossAccessors(g: ModuleGroup): Seq[String] =
    platformsOf(g).flatMap(p => Seq(p, s"${p}_test"))

  private def hasModule(g: ModuleGroup, platform: String, scalaVersion: String): Boolean =
    g.concreteModules.exists(cm => normalizedPlatform(cm.platform) == platform && cm.scalaVersion == scalaVersion)

  /** Modules of `m`, a platform can be missing for some of the Scala versions. */
  private def crossModulesList(g: ModuleGroup): String = {
    val lists = versionsFor(g).map { v =>
      v -> crossAccessors(g).filter(a => hasModule(g, a.stripSuffix("_test"), v)).map(a => s"m.$a").mkString("List(", ", ", ")")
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
      hasSharedPomBase: Boolean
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
      renderTemplates(g, builder, groupLookup, hasSharedPomBase).map(l => if l.isEmpty then l else s"  $l")

    if isMultiVersion then {
      val versionsName = sharedVersionListName.getOrElse(s"${name}ScalaVersions")
      val versionsDecl =
        if sharedVersionListName.nonEmpty then ""
        else s"local const $versionsName = ${versionsFor(g).map(v => s""""$v"""").mkString("List(", ", ", ")")}\n\n"
      val body = lines.map(l => s"    $l").mkString("\n")
      val modules =
        val hasAllModules =
          hasAllPlatforms(g) && versionsFor(g).forall(v => platformsOf(g).forall(hasModule(g, _, v)))
        if builder != Builder.Cross || hasAllModules then s"$body\n    }.get.all"
        else s"    let (m =\n$body\n    }.get)\n      ${crossModulesList(g)}"
      s"""${versionsDecl}local const ${name}Modules = $versionsName
         |  .map((sv) ->
         |$modules
         |  ).flatten()""".stripMargin
    } else s"local const $name = ${lines.mkString("\n")}\n}.get"
  }

  /** The main template has everything, or what is missing in the convention preset. The other templates are made from it
    * (`asTest()`, `asJs()`...) and only override what is different in them, for any of the Scala versions.
    */
  private def renderTemplates(
      g: ModuleGroup,
      builder: Builder,
      groupLookup: Map[String, ModuleGroup],
      hasSharedPomBase: Boolean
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

    def mainListings(m: ModuleDef, refs: Seq[ModuleDepRef], version: String): Listings = Map(
      "scalacOptions" -> optionItems(m.scalacOptions),
      "javacOptions" -> optionItems(m.javacOptions),
      "sources" -> m.sources.map(quoted),
      "resources" -> m.resources.map(quoted),
      "deps" -> m.deps.map(d => quoted(d.formatted)),
      "compileOnlyDeps" -> m.compileOnlyDeps.map(d => quoted(d.formatted)),
      "javacAnnotationProcessorDeps" -> m.annotationProcessorDeps.map(d => quoted(d.formatted)),
      "scalacPluginDeps" -> m.scalacPluginDeps.map(d => quoted(d.formatted)),
      "moduleDeps" -> moduleDeps(refs, version)
    )

    /** What tests have on their own, instead of what `asTest()` takes from the main module. */
    def testListings(m: ModuleDef, refs: Seq[ModuleDepRef], main: Listings, version: String): Listings =
      main ++ Map(
        "scalacOptions" -> m.testScalacOptions.fold(main("scalacOptions"))(optionItems),
        "javacOptions" -> m.testJavacOptions.fold(main("javacOptions"))(optionItems),
        "sources" -> m.testSources.map(quoted),
        "resources" -> m.testResources.map(quoted),
        "deps" -> m.testDeps.map(d => quoted(d.formatted)),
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

    val main = versions.map(v => v -> mainListings(mainModules(v), mainModules(v).moduleDeps, v)).toMap
    val preset = Option.when(g.usesTypelevel || g.usesTpolecat)(Preset(g.usesTypelevel))
    val scalaVersionLine = if isMultiVersion then "scalaVersion = sv" else s"""scalaVersion = "${versions.head}""""
    val publishLines = mainModules.values.map(_.publish).toSeq.distinct match {
      case Seq(Some(p)) => renderPublishInfo(p, indent = 0, useBase = hasSharedPomBase).linesIterator.toSeq
      case _            => Seq.empty
    }
    val semanticdbLine = Option.when(mainModules.values.exists(_.semanticdbEnabled))("semanticdbEnabled = true")
    val compileOrderLine = Option
      .when(mainModules.values.exists(_.compileOrder.nonEmpty)) {
        perVersion("compileOrder", versions.map(v => v -> s"\"${mainModules(v).compileOrder.getOrElse("java-then-scala")}\""))
      }
      .flatten
    val (mainType, mainConversion, platformLines) = builder match {
      case Builder.Js     => ("ScalaJsModule", ".asJs()", platformProperties("js"))
      case Builder.Native => ("ScalaNativeModule", ".asNative()", platformProperties("native"))
      case _              => ("ScalaModule", "", Seq.empty)
    }
    val mainBase = preset match {
      case Some(p) => s"(${p.template(if isMultiVersion then None else versions.headOption)}$mainConversion)"
      case None    => s"new $mainType"
    }
    val mainTemplate = Seq(s"template = $mainBase {") ++
      (Seq(scalaVersionLine) ++ platformLines ++ semanticdbLine ++ compileOrderLine ++
        listingNames.flatMap { name =>
          val items = versions.map(v => v -> main(v)(name))
          val conflicts = preset.exists(p => name == "scalacOptions" && items.exists((v, is) => p.conflictsWith(v, is)))
          val missing = if conflicts then items else items.map((v, is) => v -> preset.fold(is)(_.missing(name, v, is)))
          renderListing(name, missing, isMultiVersion, isNew = conflicts)
        } ++ publishLines).map(l => s"  $l") ++ Seq("}")

    val testTemplate = {
      val tests = versions.map { v =>
        v -> testListings(mainModules(v), mainModules(v).testModuleDeps, main(v), v)
      }.toMap
      // a default for projects that don't have tests yet
      val withDeps =
        if tests.values.exists(_("deps").nonEmpty) || builder == Builder.Js || builder == Builder.Native then tests
        else tests.view.mapValues(_ ++ Map("deps" -> Seq(quoted("org.scalameta::munit:1.3.6")))).toMap
      renderTemplate("testTemplate", "template.asTest()", renderOverrides(withDeps, main.view.mapValues(inheritedByTest).toMap))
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
        platformProperties(platform) ++ renderOverrides(platformMain, main)
      ) ++ renderTemplate(
        s"${platform}TestTemplate",
        s"${platform}Template.asTest()",
        renderOverrides(platformTest, platformMain.view.mapValues(inheritedByTest).toMap)
      )
    }

    mainTemplate ++ testTemplate ++ platformTemplates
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
    val common = itemsByVersion.head._2.distinct.filter(i => itemsByVersion.forall(_._2.contains(i)))
    def whens(ownByVersion: Seq[(String, Seq[Item])]): Seq[String] =
      ownByVersion.map(_._2).distinct.filter(_.nonEmpty).flatMap { own =>
        val versions = ownByVersion.collect { case (version, `own`) => version }
        if isMultiVersion then
          Seq(s"when (${versionsCondition(versions, itemsByVersion.map(_._1))}) {") ++ own.flatten.map(l => s"  $l") ++ Seq("}")
        else own.flatten
      }
    val (first, rest) = itemsByVersion.map { (version, items) =>
      val (before, after) =
        if name == "deps" && common.nonEmpty then items.distinct.span(i => !common.contains(i)) else (Seq.empty, items.distinct)
      (version -> before, version -> after.filterNot(common.contains))
    }.unzip
    val body = whens(first) ++ common.flatten ++ whens(rest)
    if body.isEmpty then { if isNew then Seq(s"$name = new Listing {}") else Seq.empty }
    else Seq(if isNew then s"$name = new Listing {" else s"$name {") ++ body.map(l => s"  $l") ++ Seq("}")
  }

  /** True for `versions`, out of `allVersions`. */
  private def versionsCondition(versions: Seq[String], allVersions: Seq[String]): String = {
    val major = versions.head.takeWhile(_ != '.')
    if versions.size > 1 && versions == allVersions.filter(_.startsWith(s"$major.")) then s"""sv.startsWith("$major.")"""
    else versions.map(v => s"""sv == "$v"""").mkString(" || ")
  }

  private def quoted(value: String): Item =
    Seq("\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")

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
    if target.forall(_.crossScalaVersions.isEmpty) then {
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
    p.description.foreach(d => lines += s"""${inner}description = "$d"""")
    p.homepage.foreach(h => lines += s"""${inner}url = "$h"""")
    if (p.developers.nonEmpty) {
      val devs = p.developers
        .map(d => s"""${inner2}new PomDeveloper { id = "${d.id}"; name = "${d.name}"; email = "${d.email}" }""")
        .mkString("\n")
      lines += s"${inner}developers {"
      lines += devs
      lines += s"${inner}}"
    }
    if (p.licenses.nonEmpty) {
      val lics =
        p.licenses.map(l => s"""${inner2}new PomLicense { name = "${l.name}"; url = "${l.url}" }""").mkString("\n")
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

  private def renderPublishInfo(p: PublishInfo, indent: Int, useBase: Boolean = false): String = {
    val spaces = " " * indent
    val inner = " " * (indent + 2)
    if (useBase) {
      val lines = Seq.newBuilder[String]
      lines += s"${spaces}pomSettings = (basePomSettings) {"
      lines += s"${inner}artifactId = \"${p.artifactName}\""
      if (p.version.nonEmpty) {
        lines += s"${inner}version = \"${p.version}\""
      }
      lines += s"$spaces}"
      lines.result().mkString("\n")
    } else {
      val inner2 = " " * (indent + 4)
      val lines = Seq.newBuilder[String]
      lines += s"${spaces}pomSettings {"
      lines += s"${inner}groupId = \"${p.organization}\""
      lines += s"${inner}artifactId = \"${p.artifactName}\""
      p.description.foreach(d => lines += s"""${inner}description = "$d"""")
      p.homepage.foreach(h => lines += s"""${inner}url = "$h"""")
      if (p.developers.nonEmpty) {
        val devs = p.developers
          .map(d => s"""${inner2}new PomDeveloper { id = "${d.id}"; name = "${d.name}"; email = "${d.email}" }""")
          .mkString("\n")
        lines += s"${inner}developers {"
        lines += devs
        lines += s"${inner}}"
      }
      if (p.licenses.nonEmpty) {
        val lics =
          p.licenses.map(l => s"""${inner2}new PomLicense { name = "${l.name}"; url = "${l.url}" }""").mkString("\n")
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
      lines += s"$spaces}"
      lines.result().mkString("\n")
    }
  }
}
