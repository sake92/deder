package ba.sake.deder.tooling.generated.models
import java.time.Instant
import ba.sake.tupson.*
case class ServerInfo(serverVersion: String, protocolVersion: String, projectRoot: String, pid: Long, startTime: Instant, uptimeMillis: Long, requestsServed: Long, requestErrors: Long, projectLoaded: Boolean, jvm: JvmInfo, configError: Option[String] = None) derives JsonRW
