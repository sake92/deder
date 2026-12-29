package ba.sake.deder.publish

import ba.sake.deder.tasks.IsolatedWorkerLoader
import ba.sake.deder.core.{DederException, ServerNotificationsLogger}
import ba.sake.deder.deps.DependencyResolverApi
import ba.sake.deder.publish.pgpworkerapi.PgpSignerWorker

/** Bouncy Castle is only needed when signing a publish, so it is resolved on first use instead of shipping in the
  * server JAR, see [[IsolatedWorkerLoader]].
  */
object PgpSignerWorkerLoader
    extends IsolatedWorkerLoader[PgpSignerWorker](
      toolName = "Bouncy Castle",
      // Must match `versions.bouncyCastle` in Deder's own `deder.pkl` (the version the worker is compiled against).
      baselineVersion = "1.87",
      compatibleSegments = 2,
      implClassName = "ba.sake.deder.publish.pgpworker.PgpSignerWorkerImpl",
      sharedPrefixes = Seq("ba.sake.deder.publish.pgpworkerapi."),
      toolDependencies = version => Seq(s"org.bouncycastle:bcpg-jdk18on:$version")
    )

object PgpSigner {

  /** Writes a detached `<file>.asc` signature next to each file. */
  def signFiles(
      files: Seq[os.Path],
      secretB64: String,
      passphrase: Array[Char],
      dependencyResolver: DependencyResolverApi,
      notifications: ServerNotificationsLogger
  ): Unit = {
    val worker = PgpSignerWorkerLoader.loadBaseline(dependencyResolver, notifications)
    files.foreach { file =>
      val signatureFile = file / os.up / s"${file.last}.asc"
      try worker.signFile(file.toNIO, signatureFile.toNIO, secretB64, passphrase)
      catch {
        case e: IllegalArgumentException => throw DederException(e.getMessage)
      }
    }
  }
}
