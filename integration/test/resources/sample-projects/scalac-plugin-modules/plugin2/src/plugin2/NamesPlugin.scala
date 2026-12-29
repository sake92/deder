package plugin2

import names.Names
import scala.tools.nsc.{Global, Phase}
import scala.tools.nsc.plugins.{Plugin, PluginComponent}

/** Warns about methods with a forbidden name. */
class NamesPlugin(val global: Global) extends Plugin {
  import global._
  val name = "names"
  val description = "forbids names"
  val components: List[PluginComponent] = List(Component)

  private object Component extends PluginComponent {
    val global: NamesPlugin.this.global.type = NamesPlugin.this.global
    val phaseName = "names"
    val runsAfter = List("typer")

    def newPhase(prev: Phase): Phase = new StdPhase(prev) {
      def apply(unit: CompilationUnit): Unit = unit.body.foreach {
        case d: DefDef if Names.isForbidden(d.name.toString) => reporter.warning(d.pos, "bad name v1")
        case _                                               =>
      }
    }
  }
}
