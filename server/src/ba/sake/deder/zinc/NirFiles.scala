package ba.sake.deder.zinc

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import xsbti.compile.AuxiliaryClassFiles

/** Scala Native's compiler plugin writes `X.nir` next to `X.class`, plus NIR-only definitions that have NO
  * `.class` file on the JVM side: one `X$$Lambda$N.nir` per lambda, and `X$scalanative$ReflectivelyInstantiate$.nir`
  * for reflectively instantiable classes (e.g. test suites). Zinc only knows about `.class` products, so without
  * this it never deletes `.nir` files of removed/renamed classes, and stale NIR then breaks native linking
  * ("Unreachable symbols found"), e.g. a renamed test suite stays reachable via its ReflectivelyInstantiate stub. Registering them as auxiliary files makes Zinc delete (and, transactionally,
  * restore) them together with `X.class`. On non-native modules there is no `X.nir`, so this is a cheap no-op.
  */
object NirFiles extends AuxiliaryClassFiles {

  override def associatedFiles(classFile: Path): Array[Path] = {
    val fileName = classFile.getFileName.toString
    if !fileName.endsWith(".class") then return Array.empty
    val className = fileName.stripSuffix(".class")
    val dir = classFile.getParent
    val nirFile = dir.resolve(s"$className.nir")
    if !Files.exists(nirFile) then return Array.empty
    val reflectiveInstantiation = dir.resolve(s"$className$$scalanative$$ReflectivelyInstantiate$$.nir")
    val lambdaPrefix = s"$className$$$$Lambda$$"
    val lambdaFiles =
      Using.resource(Files.list(dir)) { files =>
        files.iterator().asScala.filter { f =>
          val name = f.getFileName.toString
          name.startsWith(lambdaPrefix) && name.endsWith(".nir") &&
          name.substring(lambdaPrefix.length, name.length - ".nir".length).forall(_.isDigit)
        }.toArray
      }
    Array(nirFile, reflectiveInstantiation).filter(Files.exists(_)) ++ lambdaFiles
  }
}
