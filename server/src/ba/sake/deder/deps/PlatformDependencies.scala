package ba.sake.deder.deps

import dependency.ScalaVersion
import ba.sake.deder.config.DederProject.{
  DederModule,
  ScalaJsModule,
  ScalaJsTestModule,
  ScalaModule,
  ScalaNativeModule,
  ScalaNativeTestModule
}

/** Dependencies that every Scala, Scala.js and Scala Native module needs, and how artifacts are named on each platform. */
object PlatformDependencies {

  /** Artifact suffix like `sjs1` or `native0.5`, None for JVM modules. */
  def artifactSuffix(scalaJsVersion: Option[String], scalaNativeVersion: Option[String]): Option[String] =
    scalaJsVersion.flatMap(jsSuffix).orElse(scalaNativeVersion.flatMap(nativeSuffix))

  private def jsSuffix(scalaJsVersion: String): Option[String] =
    ScalaVersion.jsBinary(scalaJsVersion).map("sjs" + _)

  private def nativeSuffix(scalaNativeVersion: String): Option[String] =
    ScalaVersion.nativeBinary(scalaNativeVersion).map("native" + _)

  /** The standard library and the platform's own libraries, plus the test bridge for test modules. */
  def of(module: DederModule, scalaVersion: String): Seq[Dependency] = {
    val isScala3 = scalaVersion.startsWith("3.")
    module match {
      case m: ScalaJsModule =>
        val standardLibrary =
          if isScala3 then s"org.scala-lang::scala3-library::${scalaVersion}"
          else s"org.scala-lang:scala-library:${scalaVersion}"
        val testBridge = m match {
          case _: ScalaJsTestModule => Seq(jsLibrary(m, "scalajs-test-bridge"))
          case _                    => Seq.empty
        }
        Seq(
          Dependency.make(standardLibrary, scalaVersion, jsSuffix(m.scalaJsVersion)),
          jsLibrary(m, "scalajs-library")
        ) ++ testBridge
      case m: ScalaNativeModule =>
        def nativeLibrary(name: String, version: String = m.scalaNativeVersion) =
          Dependency.make(s"org.scala-native::${name}::${version}", scalaVersion, nativeSuffix(m.scalaNativeVersion))
        val nativeStandardLibrary = if isScala3 then "scala3lib" else "scalalib"
        Seq(
          jvmStandardLibrary(scalaVersion),
          nativeLibrary(nativeStandardLibrary, s"${scalaVersion}+${m.scalaNativeVersion}")
        ) ++
          Seq("javalib", "nativelib", "auxlib", "clib", "posixlib").map(nativeLibrary(_)) ++
          nativeTestInterface(m, scalaVersion)
      case _: ScalaModule => Seq(jvmStandardLibrary(scalaVersion))
      case _              => Seq.empty
    }
  }

  private def jvmStandardLibrary(scalaVersion: String): Dependency = {
    val name = if scalaVersion.startsWith("3.") then "scala3-library" else "scala-library"
    // Scala 3's one has the `_3` suffix in its name
    val separator = if scalaVersion.startsWith("3.") then "::" else ":"
    Dependency.make(s"org.scala-lang${separator}${name}:${scalaVersion}", scalaVersion)
  }

  // Scala.js publishes these only for Scala 2, Scala 3 uses the 2.13 ones
  private def jsLibrary(module: ScalaJsModule, name: String): Dependency =
    Dependency.make(
      s"org.scala-js::${name}:${module.scalaJsVersion}",
      if module.scalaVersion.startsWith("3.") then "2.13" else module.scalaVersion
    )

  private def nativeTestInterface(module: ScalaNativeModule, scalaVersion: String): Seq[Dependency] = module match {
    case m: ScalaNativeTestModule =>
      val nativeBinary = ScalaVersion.nativeBinary(m.scalaNativeVersion).get
      val artifactId = s"test-interface_native${nativeBinary}_${ScalaVersion.binary(scalaVersion)}"
      Seq(Dependency.make(s"org.scala-native:${artifactId}:${m.scalaNativeVersion}", scalaVersion))
    case _ => Seq.empty
  }

  /** Scala Native publishes its Scala standard library once per Scala line: `scalalib_native0.5_2.13` for Scala 2.13
    * and Scala 3 before 3.8, and `scalalib_native0.5_3` for Scala 3.8+, whose standard library is compiled with Scala 3.
    * The two contain the same classes. A library built for the other line (e.g. `portable-scala-reflect_native0.5_2.13`,
    * pulled in by munit) brings the other one along, and its classes can shadow the right ones at link time ("Unknown
    * method scala.Option.orNull()"). The native artifacts' POMs exclude it only from their own subtrees, so, like
    * sbt-scala-native's `excludeDependencies`, add the exclusion to every dependency, which excludes it everywhere.
    */
  def nativeScalalibExclusion(scalaVersion: String, scalaNativeVersion: String): Option[String] =
    ScalaVersion.nativeBinary(scalaNativeVersion).flatMap { nativeBinary =>
      val foreignSuffix = scalaVersion match {
        case s"3.${minor}.${_}" if minor.toIntOption.exists(_ >= 8) => Some("2.13")
        case s"2.13.${_}"                                            => Some("3")
        case _                                                       => None
      }
      foreignSuffix.map(suffix => s",exclude=org.scala-native%scalalib_native${nativeBinary}_${suffix}")
    }
}
