package ba.sake.deder.pluginhost

import java.util.concurrent.ConcurrentLinkedQueue

/** Plugins replaced by a reload. Requests that started before the reload may still be running their tasks, which load
  * classes and resources through the plugins' classloaders, so the plugins are closed only when no request is in
  * flight. A request that starts after the reload reads the new project state, so it never uses them.
  */
final class RetiredPlugins(inFlightRequests: () => Int) {

  private val plugins = ConcurrentLinkedQueue[LoadedPlugin]()

  def retire(replaced: Seq[LoadedPlugin]): Unit = replaced.foreach(plugins.add)

  /** Closes the retired plugins, unless a request is running. Call it after a reload and when a request ends. */
  def closeIfIdle(): Unit = if inFlightRequests() == 0 then closeAll()

  /** Closes the retired plugins, e.g. on shutdown. */
  def closeAll(): Unit = Iterator.continually(plugins.poll()).takeWhile(_ != null).foreach(_.close())
}
