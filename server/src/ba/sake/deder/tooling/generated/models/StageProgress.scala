package ba.sake.deder.tooling.generated.models
import ba.sake.tupson.*
case class StageProgress(currentStage: Int, totalStages: Int, completed: Seq[String] = Seq.empty, failed: Seq[String] = Seq.empty, skipped: Seq[String] = Seq.empty, running: Seq[String] = Seq.empty, pending: Seq[String] = Seq.empty) derives JsonRW
