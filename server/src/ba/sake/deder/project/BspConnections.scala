package ba.sake.deder.project

import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal
import com.typesafe.scalalogging.StrictLogging
import ba.sake.deder.core.BuildProblem
import ba.sake.deder.config.DederProject.DederModule

/** What the server tells a connected BSP client on its own, outside of the client's requests. */
trait BspConnection {

  def publishBuildProblems(problems: Seq[BuildProblem]): Unit

  /** Shows plugin load failures in the IDE (they'd otherwise only be visible in `deder plugins` / CLI output). */
  def showPluginWarnings(warnings: Seq[String]): Unit

  /** Tells the client which build targets a `deder.pkl` reload created, deleted or changed. */
  def notifyBuildTargetsChanged(oldModules: Seq[DederModule], newModules: Seq[DederModule]): Unit

  /** Gracefully ends the BSP session, when the server is shutting down. */
  def initiateShutdown(): Unit

  /** Removes completed (stale) in-flight compilation entries and returns the count. */
  private[deder] def cleanupCompletedInFlight(): Int
}

/** The BSP clients connected to this server. */
class BspConnections extends StrictLogging {

  private val connections = new ConcurrentLinkedQueue[BspConnection]()

  // last plugin warnings sent to BSP clients; only changes are re-sent, so saving deder.pkl doesn't re-popup.
  private var lastPluginWarnings = Seq.empty[String]

  def add(connection: BspConnection): Unit =
    connections.add(connection)

  def remove(connection: BspConnection): Unit =
    connections.remove(connection)

  def publishBuildProblems(problems: Seq[BuildProblem]): Unit =
    connections.asScala.foreach(_.publishBuildProblems(problems))

  def showPluginWarnings(warnings: Seq[String]): Unit =
    if warnings != lastPluginWarnings then {
      lastPluginWarnings = warnings
      connections.asScala.foreach(_.showPluginWarnings(warnings))
    }

  def notifyBuildTargetsChanged(oldModules: Seq[DederModule], newModules: Seq[DederModule]): Unit =
    connections.asScala.foreach(_.notifyBuildTargetsChanged(oldModules, newModules))

  def initiateShutdown(): Unit = {
    val snapshot = connections.asScala.toSeq
    if snapshot.nonEmpty then {
      logger.info(s"Notifying ${snapshot.size} BSP client(s) of impending shutdown...")
      snapshot.foreach { connection =>
        try connection.initiateShutdown()
        catch { case NonFatal(e) => logger.warn(s"Error notifying BSP client: ${e.getMessage}") }
      }
    }
  }

  private[deder] def cleanupCompletedInFlight(): Int =
    connections.asScala.map(_.cleanupCompletedInFlight()).sum
}
