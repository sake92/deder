package ba.sake.deder.zinc

import java.nio.file.{FileSystems, Files}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import sbt.internal.inc.Analysis
import xsbti.compile.{AnalysisContents, AnalysisStore}

/** Stores the analysis of a module's early output (see [[ba.sake.deder.core.Pipelining]]), and keeps the early JAR in
  * line with it. Zinc 1.13 deletes only Scala 2 signatures (`.sig`) of removed classes from the JAR. With a stale `.tasty`
  * dependent modules would still compile, and fail at runtime.
  */
private[zinc] final class EarlyOutputStore(jar: os.Path, underlying: AnalysisStore) extends AnalysisStore {

  // the last stored analysis; None if this compilation didn't change anything
  @volatile private var classFiles: Option[Set[String]] = None

  override def get(): java.util.Optional[AnalysisContents] = underlying.get()

  override def unsafeGet(): AnalysisContents = underlying.unsafeGet()

  override def set(contents: AnalysisContents): Unit = {
    underlying.set(contents)
    classFiles = contents.getAnalysis match {
      case analysis: Analysis => Some(analysis.relations.productClassName._2s.map(_.replace('.', '/')).toSet)
      case _                  => None
    }
  }

  /** Must be called after Zinc merged the new signatures into the JAR, and before anything reads it. */
  def deleteStaleTasty(): Unit = classFiles.foreach { known =>
    // an object without a class has only `Foo$` as its class name, but its file is `Foo.tasty`
    def isStale(path: String) = {
      val name = path.stripPrefix("/").stripSuffix(".tasty")
      !known(name) && !known(name + "$")
    }
    Using.resource(FileSystems.newFileSystem(jar.toNIO)) { fs =>
      val stale = Using.resource(Files.walk(fs.getPath("/"))) { files =>
        files.iterator().asScala.filter(f => f.toString.endsWith(".tasty") && isStale(f.toString)).toList
      }
      stale.foreach(Files.delete)
    }
  }
}
