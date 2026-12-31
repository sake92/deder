package ba.sake.deder.zinc

class ScalaLibraryJarSuite extends munit.FunSuite {

  test("JARs of the Scala library are recognized on all platforms") {
    Seq(
      "scala-library.jar",
      "scala-library-2.13.18.jar",
      "scala-library-3.9.0.jar",
      "scala3-library_3-3.3.9.jar",
      "scala3-library_sjs1_3-3.9.0.jar",
      "scalajs-library_2.13-1.23.0.jar"
    ).foreach(name => assert(ZincCompiler.isScalaLibraryJar(name), name))
  }

  test("other libraries with a similar name are not the Scala library") {
    Seq(
      // the libraries of Scala Native have macros
      "nativelib_native0.5_3-0.5.14.jar",
      "javalib_native0.5_3-0.5.14.jar",
      "clib_native0.5_3-0.5.14.jar",
      "scala3lib_native0.5_3-3.9.0%2B0.5.14.jar",
      "scalalib_native0.5_2.13-2.13.18%2B0.5.14.jar",
      "scalalib-core_3-11.13.0.jar",
      "scalalib_3-1.0.0.jar",
      "scala-library-extras_3-1.0.0.jar",
      "clib-1.0.0.jar",
      "javalib-utils-1.0.0.jar"
    ).foreach(name => assert(!ZincCompiler.isScalaLibraryJar(name), name))
  }
}
