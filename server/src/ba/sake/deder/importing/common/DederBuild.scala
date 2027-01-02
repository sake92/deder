package ba.sake.deder.importing.common

import ba.sake.deder.config.DederProject

/** Top-level representation of a deder.pkl project. Build-tool-agnostic. */
case class DederBuild(
    moduleGroups: Seq[ModuleGroup],
    repositories: Seq[RepositoryDef]
)

/** A group of modules sharing a root and builder variable. concreteModules preserve the exported scala-version/platform
  * slices.
  */
case class ModuleGroup(
    builderVarName: String,
    root: String,
    layout: DederProject.DirLayout,
    crossScalaVersions: Seq[String],
    concreteModules: Seq[ConcreteModule],
    usesTpolecat: Boolean = false,
    usesTypelevel: Boolean = false
):
  private def platformModule(platforms: Set[String]): Option[ModuleDef] =
    concreteModules.find(cm => platforms.contains(cm.platform)).map(_.module)

  def jvmModule: ModuleDef =
    platformModule(Set("main", "jvm")).get

  def jsModule: Option[ModuleDef] =
    platformModule(Set("js"))

  def nativeModule: Option[ModuleDef] =
    platformModule(Set("native"))

  def hasJsModule: Boolean =
    concreteModules.exists(_.platform == "js")

  def hasNativeModule: Boolean =
    concreteModules.exists(_.platform == "native")

object ModuleGroup:
  def apply(
      builderVarName: String,
      root: String,
      layout: DederProject.DirLayout,
      crossScalaVersions: Seq[String],
      jvmModule: ModuleDef,
      jsModule: Option[ModuleDef],
      nativeModule: Option[ModuleDef],
      hasJsModule: Boolean,
      hasNativeModule: Boolean,
      usesTpolecat: Boolean,
      usesTypelevel: Boolean
  ): ModuleGroup =
    val versions = if crossScalaVersions.nonEmpty then crossScalaVersions else Seq(jvmModule.scalaVersion)
    val jvmPlatform = if hasJsModule || hasNativeModule then "jvm" else "main"
    val concreteModules = versions.flatMap { scalaVersion =>
      Seq(
        Some(ConcreteModule(builderVarName, scalaVersion, jvmPlatform, jvmModule.copy(scalaVersion = scalaVersion))),
        jsModule.map(m => ConcreteModule(builderVarName, scalaVersion, "js", m.copy(scalaVersion = scalaVersion))),
        nativeModule.map(m =>
          ConcreteModule(builderVarName, scalaVersion, "native", m.copy(scalaVersion = scalaVersion))
        )
      ).flatten
    }
    new ModuleGroup(builderVarName, root, layout, crossScalaVersions, concreteModules, usesTpolecat, usesTypelevel)

case class ConcreteModule(
    sbtProjectId: String,
    scalaVersion: String,
    platform: String,
    module: ModuleDef
)

/** All properties of one concrete module (single platform). */
case class ModuleDef(
    scalaVersion: String,
    scalacOptions: Seq[String],
    javacOptions: Seq[String],
    deps: Seq[DepDef],
    scalacPluginDeps: Seq[DepDef],
    testDeps: Seq[DepDef],
    moduleDeps: Seq[ModuleDepRef],
    testModuleDeps: Seq[ModuleDepRef],
    scalaJsVersion: Option[String],
    scalaNativeVersion: Option[String],
    publish: Option[PublishInfo],
    sources: Seq[String],
    testSources: Seq[String],
    resources: Seq[String],
    testResources: Seq[String],
    compileOnlyDeps: Seq[DepDef] = Seq.empty,
    annotationProcessorDeps: Seq[DepDef] = Seq.empty,
    // in addition to scalacPluginDeps
    testScalacPluginDeps: Seq[DepDef] = Seq.empty,
    // false if the build doesn't enable it: then Deder's default applies, which depends on `CI`
    semanticdbEnabled: Boolean = false,
    pipelining: Boolean = false,
    // None if tests have the same options as main
    testScalacOptions: Option[Seq[String]] = None,
    testJavacOptions: Option[Seq[String]] = None,
    // of the Scala.js or Scala Native module
    platformProperties: Seq[PlatformProperty] = Seq.empty,
    // None for Deder's default
    compileOrder: Option[String] = None,
    testJvmOptions: Seq[String] = Seq.empty,
    // instead of the module's root
    testsRunInProjectRoot: Boolean = false,
    // the build has a test module, but skips it
    isTestSkipped: Boolean = false,
    // otherwise `publish` is only the metadata
    isPublished: Boolean = false,
    // in the manifest of the JAR
    automaticModuleName: Option[String] = None,
    mainClass: Option[String] = None,
    jvmOptions: Seq[String] = Seq.empty,
    forcedVersions: Seq[DepDef] = Seq.empty,
    forkEnv: Map[String, String] = Map.empty,
    testForkEnv: Map[String, String] = Map.empty,
    // in addition to main and test, e.g. integration tests
    extraModules: Seq[ExtraModule] = Seq.empty
)

/** A module made from the main or test one of the same project, with its own sources.
  *
  * @param name
  *   added to the id of the main module, e.g. `it` for `app-it`
  * @param moduleDeps
  *   all of them, also those of the same project
  */
case class ExtraModule(
    name: String,
    isTest: Boolean,
    scalacOptions: Seq[String],
    javacOptions: Seq[String],
    sources: Seq[String],
    resources: Seq[String],
    deps: Seq[DepDef],
    moduleDeps: Seq[ModuleDepRef],
    jvmOptions: Seq[String],
    forkEnv: Map[String, String],
    mainClass: Option[String],
    testsRunInProjectRoot: Boolean
)

/** A property with a rendered Pkl value, and its default in Deder. */
case class PlatformProperty(name: String, value: String, default: String)

/** A dependency with its formatted Pkl string and metadata for summary. */
case class DepDef(
    formatted: String,
    organization: String,
    name: String
)

/** Reference to another module group's module. */
case class ModuleDepRef(
    targetGroup: String,
    targetPlatform: String,
    targetScalaVersion: Option[String] = None,
    isTest: Boolean,
    // name of the ExtraModule, None for main and test
    extraModule: Option[String] = None
)

/** Publish metadata (maps to DederProject pomSettings / publishTo). */
case class PublishInfo(
    organization: String,
    artifactName: String,
    version: String,
    description: Option[String],
    homepage: Option[String],
    developers: Seq[DeveloperDef],
    licenses: Seq[LicenseDef],
    scmInfo: Option[ScmDef],
    versionScheme: Option[String] = None
)

case class DeveloperDef(id: Option[String], name: Option[String], email: Option[String]) {

  /** The `PomDeveloper` in `deder.pkl`, with only the properties that are set. */
  def pkl: String = {
    val properties = Seq("id" -> id, "name" -> name, "email" -> email).collect { case (property, Some(value)) =>
      s"$property = ${PklStrings.literal(value)}"
    }
    s"new PomDeveloper { ${properties.mkString("; ")} }"
  }
}

object DeveloperDef {

  /** None if nothing is known about the developer. */
  def of(id: Option[String], name: Option[String], email: Option[String]): Option[DeveloperDef] = {
    def nonBlank(value: Option[String]) = value.map(_.trim).filter(_.nonEmpty)
    val developer = DeveloperDef(nonBlank(id), nonBlank(name), nonBlank(email))
    Option.when(developer != DeveloperDef(None, None, None))(developer)
  }
}

case class LicenseDef(name: String, url: String)
case class ScmDef(browseUrl: String, connection: String, devConnection: Option[String])
case class RepositoryDef(url: String)

