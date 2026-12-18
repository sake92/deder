package ba.sake.deder.tooling.generated.models
import ba.sake.tupson.*
case class Task(name: String, description: String, category: String, kind: String, singleton: Boolean, supportedModuleTypes: Seq[String] = Seq.empty, plugin: Option[String] = None) derives JsonRW
