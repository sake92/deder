package ba.sake.deder.compilation

import scala.jdk.CollectionConverters.*
import ba.sake.tupson.JsonRW
import ba.sake.deder.core.{
  DederException,
  DederPath,
  ModulePaths,
  ServerNotification,
  ServerNotificationsLogger,
  hashStr
}
import ba.sake.deder.config.DederProject.{DederModule, JavaModule, ScalaJsModule, ScalaNativeModule}
import ba.sake.deder.plugin.Hashable
import ba.sake.deder.zinc.JdkUtils

/** The sources of a multi-release JAR for one Java version, `multiReleaseSources` in config. */
case class MultiReleaseVersion(version: Int, sources: Seq[String], javacOptions: Seq[String]) derives JsonRW {

  def sourceDirs(module: DederModule): Seq[DederPath] =
    sources.map(ModulePaths.resolveInProject(module, "multiReleaseSources", _))

  /** All sources of this version. Fails for what would silently be left out of the JAR. */
  def sourceFiles(module: DederModule): Seq[os.Path] = {
    def fail(reason: String) =
      throw DederException(s"`multiReleaseSources` of module `${module.id}` for Java ${version}: ${reason}")
    val files = sourceDirs(module).map(_.absPath).flatMap { dir =>
      if !os.isDir(dir) then fail(s"directory not found: ${dir}")
      os.walk(dir).filter(os.isFile(_))
    }
    files.find(_.ext == "scala").foreach(file => fail(s"only Java sources are supported, but found ${file}"))
    files.filter(_.ext == "java").distinct
  }
}

object MultiRelease {

  /** Directory of a version's classes, in the JAR and in the directory with the classes of all versions. */
  def versionDir(version: Int): os.SubPath =
    os.sub / "META-INF" / "versions" / version.toString

  /** The module's versions, oldest first. None for Scala.js and Scala Native, which don't run JARs. */
  def versions(module: DederModule): Seq[MultiReleaseVersion] = module match {
    case _: (ScalaJsModule | ScalaNativeModule) => Seq.empty
    case m: JavaModule =>
      val versions = m.multiReleaseSources.asScala.toSeq
        .map { (version, config) =>
          val sources = config.sources.asScala.toSeq
          MultiReleaseVersion(
            version.toInt,
            // Maven and sbt layouts set their own default in DederProject.pkl
            if sources.isEmpty then Seq(s"src-java$version") else sources,
            config.javacOptions.asScala.toSeq
          )
        }
        .sortBy(_.version)
      for
        javaVersion <- Option(m.javaVersion)
        lowest <- versions.headOption
        if lowest.version <= JdkUtils.getVersion(javaVersion)
      do
        throw DederException(
          s"`multiReleaseSources` of module `${m.id}` has Java ${lowest.version}, " +
            s"which must be newer than its `javaVersion` (${javaVersion})"
        )
      versions
    case _ => Seq.empty
  }
}

/** A module's classes of all Java versions in one JAR. The JVM ignores `META-INF/versions` in directories, so this
  * takes the place of `classesDir` on runtime classpaths.
  */
case class MultiReleaseJar(classesDir: DederPath, jar: DederPath) derives JsonRW

object MultiReleaseJar {
  // The name of the JAR has the hash of all its inputs, so there is no need to hash its contents.
  given Hashable[MultiReleaseJar] with {
    def hash(value: MultiReleaseJar): String = s"${value.classesDir.path}=${value.jar.path}".hashStr
  }
}

/** Reports several compiler runs as one compilation of the module: clients expect one start and one end. */
class SingleCompilationNotifications(delegate: ServerNotificationsLogger, moduleId: String)
    extends ServerNotificationsLogger(_ => ()) {
  private var started = false
  private var running = false
  private var failed = false
  private var errors = 0
  private var warnings = 0

  override def add(notification: ServerNotification): Unit = synchronized {
    notification match {
      case _: ServerNotification.CompileStarted =>
        if !started then delegate.add(notification)
        started = true
        running = true
      case ServerNotification.CompileFinished(_, e, w) =>
        running = false
        errors += e
        warnings += w
      case ServerNotification.CompileFailed(_, e, w) =>
        running = false
        failed = true
        errors += e
        warnings += w
      case other => delegate.add(other)
    }
  }

  /** Reports the end, except of a cancelled run, which doesn't report one itself either. */
  def finish(): Unit = synchronized {
    if running then ()
    else if failed then delegate.add(ServerNotification.CompileFailed(moduleId, errors, warnings))
    else if started then delegate.add(ServerNotification.CompileFinished(moduleId, errors, warnings))
  }
}
