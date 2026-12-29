package ba.sake.deder.core

import java.util as ju

final case class ServerProperties(
    logLevel: String,
    maxInactiveSeconds: Int,
    taskLockTimeoutSeconds: Int,
    cancelGracePeriodMs: Long,
    forkTestFlushIntervalMs: Long,
    compileProgressIntervalMs: Long,
    watchDebounceMillis: Int,
    logRolloverPattern: String,
    logMaxHistory: Int,
    logTotalSizeCap: String,
    toolingOutputRequests: Int,
    toolingOutputMaxEntries: Int,
    pklHttpRewrites: String
) {
  require(taskLockTimeoutSeconds > 0, "taskLockTimeoutSeconds must be > 0")
  require(cancelGracePeriodMs >= 0, "cancelGracePeriodMs must be >= 0")
  require(compileProgressIntervalMs >= 0, "compileProgressIntervalMs must be >= 0")
  require(logMaxHistory >= 0, "logMaxHistory must be >= 0")
  require(toolingOutputRequests >= 0, "toolingOutputRequests must be >= 0")
  require(toolingOutputMaxEntries >= 1, "toolingOutputMaxEntries must be >= 1")
}

object ServerProperties {
  def from(props: ju.Properties): ServerProperties = {
    val logLevel = props.getProperty("logLevel", "INFO").toUpperCase
    val maxInactiveSeconds = props.getProperty("maxInactiveSeconds", "1800").toInt
    val taskLockTimeoutSeconds = props.getProperty("taskLockTimeoutSeconds", "600").toInt
    val cancelGracePeriodMs = props.getProperty("cancelGracePeriodMs", "1500").toLong
    val forkTestFlushIntervalMs = props.getProperty("forkTestFlushIntervalMs", "1000").toLong
    val compileProgressIntervalMs = props.getProperty("compileProgressIntervalMs", "500").toLong
    val watchDebounceMillis = props.getProperty("watchDebounceMillis", "300").toInt
    val logRolloverPattern = props.getProperty("logRolloverPattern", "%d{yyyy-MM-dd-HH}")
    val logMaxHistory = props.getProperty("logMaxHistory", "7").toInt
    val logTotalSizeCap = props.getProperty("logTotalSizeCap", "1GB")
    val toolingOutputRequests = props.getProperty("toolingOutputRequests", "10").toInt
    val toolingOutputMaxEntries = props.getProperty("toolingOutputMaxEntries", "5000").toInt
    val pklHttpRewrites = props.getProperty("pklHttpRewrites", "")
    ServerProperties(
      logLevel,
      maxInactiveSeconds,
      taskLockTimeoutSeconds,
      cancelGracePeriodMs,
      forkTestFlushIntervalMs,
      compileProgressIntervalMs,
      watchDebounceMillis,
      logRolloverPattern,
      logMaxHistory,
      logTotalSizeCap,
      toolingOutputRequests,
      toolingOutputMaxEntries,
      pklHttpRewrites
    )
  }
}
