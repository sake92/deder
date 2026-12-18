package ba.sake.deder.tooling.generated.models
import ba.sake.tupson.*
case class Module(id: String, `type`: String, root: String, moduleDeps: Seq[String] = Seq.empty, scalaVersion: Option[String] = None, scalaJsVersion: Option[String] = None, scalaNativeVersion: Option[String] = None) derives JsonRW
