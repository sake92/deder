package ba.sake.deder.importing.maven

import ba.sake.deder.zinc.JdkUtils

/** JVM options about Java modules, e.g. `--add-opens`. Surefire can run tests as a Java module, Deder runs them on the
  * classpath. There the module of the project doesn't exist, its code is in `ALL-UNNAMED`.
  */
object TestModuleOptions {

  // `<module>/<package>=<modules>` or `<module>=<modules>`
  private val AccessOptions = Set("--add-opens", "--add-exports", "--add-reads")

  def forClasspath(options: Seq[String]): Seq[String] = options match {
    case name +: value +: rest if AccessOptions(name) || name == "--add-modules" =>
      converted(name, value).toSeq.flatMap(v => Seq(name, v)) ++ forClasspath(rest)
    case option +: rest =>
      val converted = option.split("=", 2) match {
        case Array(name, value) if AccessOptions(name) || name == "--add-modules" =>
          this.converted(name, value).map(v => s"$name=$v")
        case _ => Some(option)
      }
      converted.toSeq ++ forClasspath(rest)
    case _ => Seq.empty
  }

  private def converted(name: String, value: String): Option[String] =
    if name == "--add-modules" then
      val modules = value.split(",").filter(m => m.startsWith("ALL-") || JdkUtils.moduleNames(m))
      Option.when(modules.nonEmpty)(modules.mkString(","))
    else
      value.split("=", 2) match {
        case Array(from, to) =>
          val targets = to.split(",").map(m => if JdkUtils.moduleNames(m) then m else "ALL-UNNAMED").distinct
          Option.when(JdkUtils.moduleNames(from.takeWhile(_ != '/')))(s"$from=${targets.mkString(",")}")
        case _ => Some(value)
      }
}
