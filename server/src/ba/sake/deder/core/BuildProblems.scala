package ba.sake.deder.core

import java.util.concurrent.ConcurrentHashMap
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal
import coursierapi.error.{CoursierError, DownloadingArtifactsError}

/** A problem with the build itself, not with the code: shown to IDEs as a diagnostic in a config file.
  *
  * @param line
  *   0-based
  * @param startColumn
  *   0-based, inclusive
  * @param endColumn
  *   0-based, exclusive
  * @param moduleIds
  *   the modules it affects, empty for a problem of the whole project (e.g. a config error)
  */
case class BuildProblem(
    file: os.Path,
    line: Int,
    startColumn: Int,
    endColumn: Int,
    message: String,
    moduleIds: Seq[String]
)

/** The current build problems: dependencies that don't resolve, per module and task, and the config error, if any.
  * Calls `onChange` with all problems whenever they change.
  */
class BuildProblems(configFiles: () => Seq[os.Path], onChange: Seq[BuildProblem] => Unit) {

  private val taskProblems = new ConcurrentHashMap[(String, String), Seq[BuildProblem]]()
  @volatile private var configProblem: Option[BuildProblem] = None
  private var lastPublished = Seq.empty[BuildProblem]

  /** Problems on the same spot (e.g. one dependency of a template used by several modules) are merged. */
  def all: Seq[BuildProblem] = {
    val merged = taskProblems.values.asScala.toSeq.flatten
      .groupBy(p => (p.file, p.line, p.startColumn, p.endColumn, p.message))
      .toSeq
      .map { case (_, ps) => ps.head.copy(moduleIds = ps.flatMap(_.moduleIds).distinct.sorted) }
      .sortBy(p => (p.file.toString, p.line, p.startColumn, p.message))
    configProblem.toSeq ++ merged
  }

  /** Called after each execution of a task: a dependency resolution error makes problems, a success clears them. */
  def taskFinished(moduleId: String, taskName: String, error: Option[Throwable]): Unit = {
    val key = (moduleId, taskName)
    val problems = error.flatMap(BuildProblems.coursierError) match {
      case Some(e) => BuildProblems.dependencyProblems(e, moduleId, configFiles())
      case None    => Seq.empty
    }
    val changed =
      if problems.isEmpty then taskProblems.remove(key) != null
      else taskProblems.put(key, problems) != problems
    if changed then publish()
  }

  /** Called after each config reload, with its error, if any. */
  def configLoaded(error: Option[String]): Unit = {
    val problem = error.flatMap(BuildProblems.configProblem(_, configFiles()))
    if problem != configProblem then {
      configProblem = problem
      publish()
    }
  }

  private def publish(): Unit = {
    val current = all
    val changed = synchronized {
      val c = current != lastPublished
      lastPublished = current
      c
    }
    if changed then onChange(current)
  }
}

object BuildProblems {

  /** A dependency that failed: `org` is unknown when only the artifact URL is known. */
  case class FailedDependency(org: Option[String], name: String, version: String)

  private val ErrorDownloading = """Error downloading ([^\s:]+):([^\s:]+):(\S+)""".r

  def coursierError(e: Throwable): Option[CoursierError] =
    Iterator.iterate(e)(_.getCause).takeWhile(_ != null).take(20).collectFirst { case ce: CoursierError => ce }

  /** The dependencies a Coursier error is about, with the error message for each. */
  def failedDependencies(e: CoursierError): Seq[(FailedDependency, String)] = e match {
    case d: DownloadingArtifactsError =>
      d.getErrors.asScala.toSeq.flatMap { (url, msg) =>
        // Maven layout: .../<name>/<version>/<file>
        val segments = url.split('/').filter(_.nonEmpty)
        Option.when(segments.length >= 3) {
          FailedDependency(None, segments(segments.length - 3), segments(segments.length - 2)) -> msg
        }
      }
    case _ =>
      // "Error downloading org:name:version" followed by indented details
      val msg = Option(e.getMessage).getOrElse("")
      val blocks = msg.split("\n(?=Error downloading )").toSeq
      blocks.flatMap { block =>
        ErrorDownloading.findFirstMatchIn(block).map { m =>
          FailedDependency(Some(m.group(1)), m.group(2), m.group(3)) -> block.trim
        }
      }
  }

  def dependencyProblems(e: CoursierError, moduleId: String, configFiles: Seq[os.Path]): Seq[BuildProblem] = {
    val failed = failedDependencies(e)
    val mainFile = configFiles.headOption
    if failed.isEmpty then
      mainFile.toSeq.map(f => BuildProblem(f, 0, 0, 0, firstLines(e.getMessage), Seq(moduleId)))
    else
      failed.flatMap { (dep, msg) =>
        val coords = s"${dep.org.map(_ + ":").getOrElse("")}${dep.name}:${dep.version}"
        val found = configFiles.iterator.flatMap { f =>
          readLines(f).flatMap(lines => findDependency(lines, dep)).map(f -> _)
        }.nextOption()
        found match {
          case Some((file, (line, start, end))) =>
            Some(BuildProblem(file, line, start, end, s"Can't resolve $coords\n${details(msg)}".trim, Seq(moduleId)))
          case None =>
            // a transitive dependency: nothing to point at
            mainFile.map(f =>
              BuildProblem(f, 0, 0, 0, s"Can't resolve $coords (transitive)\n${details(msg)}".trim, Seq(moduleId))
            )
        }
      }
  }

  private val StringLiteral = """"([^"\\\n]*)"""".r

  /** Line, start and end column of the first string literal that declares `dep`, e.g. `"org::name:1.0,exclude=..."`.
    * A Scala suffix (`name_3`, `name_sjs1_3`) of the resolved name matches the declared base name.
    */
  def findDependency(lines: IndexedSeq[String], dep: FailedDependency): Option[(Int, Int, Int)] =
    lines.iterator.zipWithIndex.flatMap { (text, lineIdx) =>
      StringLiteral.findAllMatchIn(text).collect {
        case m if declares(m.group(1), dep) => (lineIdx, m.start, m.end)
      }
    }.nextOption()

  private def declares(literal: String, dep: FailedDependency): Boolean = {
    val parts = literal.takeWhile(_ != ',').split(':').filter(_.nonEmpty)
    parts.length >= 2 && {
      val org = parts(0)
      val name = parts(1)
      dep.org.forall(_ == org) && (dep.name == name || dep.name.startsWith(name + "_"))
    }
  }

  private val PklLine = """(?m)^(\d+) \| .*$""".r
  private val PklFile = """\((file:[^,)\s]+)""".r

  /** A config error as a problem: evaluation errors at the line Pkl reports. Syntax errors are left to the Pkl
    * language server, which reports them as you type. Errors not from Pkl (e.g. duplicate module ids) go on line 1.
    */
  def configProblem(error: String, configFiles: Seq[os.Path]): Option[BuildProblem] =
    configFiles.headOption.filter(os.exists).flatMap { mainFile =>
      val pklError = error.indexOf("–– Pkl Error ––")
      if pklError < 0 then Some(BuildProblem(mainFile, 0, 0, 0, firstLines(error), Seq.empty))
      else {
        val body = error.substring(pklError + "–– Pkl Error ––".length).trim
        val message = body.split("\n\n").headOption.map(_.trim).filter(_.nonEmpty).getOrElse(body)
        // the stack trace: each frame is a snippet ("44 | code", a caret line) and "at ... (file:...)". The first
        // frames can be in the schema (e.g. a validation in DederProject.pkl): point at the first in the project's files
        val frames = PklLine.findAllMatchIn(body).toSeq.flatMap { m =>
          val line = m.group(1).toInt - 1
          val afterSnippet = body.substring(m.end)
          val caretColumn = afterSnippet.linesIterator.drop(1).nextOption().map(_.indexOf('^')).filter(_ >= 0)
          val prefix = m.group(1).length + 3 // "44 | "
          val column = caretColumn.map(c => math.max(0, c - prefix)).getOrElse(0)
          val frameText = afterSnippet.split("\n\n").headOption.getOrElse("")
          PklFile
            .findFirstMatchIn(frameText)
            .flatMap(f =>
              try Some(os.Path(java.nio.file.Paths.get(java.net.URI.create(f.group(1)))))
              catch case NonFatal(_) => None
            )
            .map(file => (file, line, column))
        }
        // the project's own files: a schema amended by a local path is tracked too, but lives outside the project
        val projectDir = mainFile / os.up
        val location = frames.find((file, _, _) => configFiles.contains(file) && file.startsWith(projectDir))
        location match {
          case Some((file, _, _)) if isSyntaxError(file) => None
          case Some((file, line, column)) =>
            val lineLength = readLines(file).flatMap(_.lift(line)).map(_.length).getOrElse(column)
            Some(BuildProblem(file, line, column, math.max(column, lineLength), message, Seq.empty))
          case None => Some(BuildProblem(mainFile, 0, 0, 0, message, Seq.empty))
        }
      }
    }

  private def isSyntaxError(file: os.Path): Boolean =
    try {
      new org.pkl.parser.Parser().parseModule(os.read(file))
      false
    } catch {
      case _: org.pkl.parser.ParserError => true
      case NonFatal(_)                   => false
    }

  private def readLines(file: os.Path): Option[IndexedSeq[String]] =
    try Some(os.read.lines(file))
    catch case NonFatal(_) => None

  private def firstLines(msg: String): String =
    Option(msg).getOrElse("").linesIterator.take(5).mkString("\n").trim

  /** The detail lines of a Coursier message (where it looked), without the "Error downloading" header. */
  private def details(msg: String): String =
    msg.linesIterator.map(_.trim).filter(l => l.nonEmpty && !l.startsWith("Error downloading")).take(4).mkString("\n")
}
