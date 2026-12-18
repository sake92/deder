package ba.sake.deder.tooling.generated.models
import java.time.Instant
import ba.sake.tupson.*
case class Request(requestId: String, caller: String, task: String, startTime: Instant, state: RequestState, moduleIds: Seq[String] = Seq.empty, lockProgress: Option[LockProgress] = None, stageProgress: Option[StageProgress] = None, finished: Option[Finished] = None) derives JsonRW
