package plugin3

import dotty.tools.dotc.ast.tpd
import dotty.tools.dotc.core.Contexts.Context
import dotty.tools.dotc.plugins.{PluginPhase, StandardPlugin}
import dotty.tools.dotc.report
import dotty.tools.dotc.transform.Pickler
import names.Names

/** Warns about methods with a forbidden name. */
class NamesPlugin extends StandardPlugin {
  val name = "names"
  val description = "forbids names"
  override def init(options: List[String]): List[PluginPhase] = List(NamesPhase())
}

class NamesPhase extends PluginPhase {
  val phaseName = "names"
  override val runsAfter = Set(Pickler.name)

  override def transformDefDef(tree: tpd.DefDef)(using Context): tpd.Tree = {
    if Names.isForbidden(tree.name.toString) then report.warning("bad name v1", tree.srcPos)
    tree
  }
}
