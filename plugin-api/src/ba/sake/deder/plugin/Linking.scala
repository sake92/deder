package ba.sake.deder.plugin

import ba.sake.deder.plugin.internal.DataClass

/** Result of linking a Scala.js module, see [[ScalaJsTasks]]. */
final class JsLinkOutput private (
    /** Directory with the linked files, e.g. `main.js`. */
    val outputDir: os.Path
) extends DataClass {
  protected def fields: Product = Tuple1(outputDir)

  override def toString: String = s"JsLinkOutput(outputDir = $outputDir)"
}

object JsLinkOutput {
  def apply(outputDir: os.Path): JsLinkOutput = new JsLinkOutput(outputDir)
}

/** Result of linking a Scala Native module, see [[ScalaNativeTasks]]. */
final class NativeLinkOutput private (
    /** The linked executable file. */
    val executable: os.Path
) extends DataClass {
  protected def fields: Product = Tuple1(executable)

  override def toString: String = s"NativeLinkOutput(executable = $executable)"
}

object NativeLinkOutput {
  def apply(executable: os.Path): NativeLinkOutput = new NativeLinkOutput(executable)
}
