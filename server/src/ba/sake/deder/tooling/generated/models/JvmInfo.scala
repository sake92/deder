package ba.sake.deder.tooling.generated.models
import ba.sake.tupson.*
case class JvmInfo(javaVersion: String, javaVendor: String, osName: String, osArch: String, processors: Int, heapUsedBytes: Long, heapMaxBytes: Long) derives JsonRW
