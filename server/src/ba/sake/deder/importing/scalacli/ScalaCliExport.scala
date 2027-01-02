package ba.sake.deder.importing.scalacli

import ba.sake.tupson.JsonRW

/** The output of `scala-cli --power export --json`. Paths are absolute. */
case class ScalaCliExport(
    scalaVersion: String,
    platform: String = "JVM", // JVM, JS, Native
    scalaJsVersion: Option[String] = None,
    scalaNativeVersion: Option[String] = None,
    mainClass: Option[String] = None,
    scopes: Map[String, ScalaCliScope] = Map.empty
) derives JsonRW

case class ScalaCliScope(
    sources: Seq[String] = Seq.empty,
    scalacOptions: Seq[String] = Seq.empty,
    scalaCompilerPlugins: Seq[ScalaCliDependency] = Seq.empty,
    dependencies: Seq[ScalaCliDependency] = Seq.empty,
    compileOnlyDependencies: Seq[ScalaCliDependency] = Seq.empty,
    resolvers: Seq[String] = Seq.empty,
    resourceDirs: Seq[String] = Seq.empty
) derives JsonRW

case class ScalaCliDependency(
    groupId: String,
    artifactId: ScalaCliArtifactId,
    version: String
) derives JsonRW

/** `name` as declared (`os-lib`), `fullName` with the Scala and platform suffix (`os-lib_3`, `foo_sjs1_3`). */
case class ScalaCliArtifactId(name: String, fullName: String) derives JsonRW
