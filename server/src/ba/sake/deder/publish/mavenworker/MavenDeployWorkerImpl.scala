package ba.sake.deder.publish.mavenworker

import java.nio.file.Path
import java.util.function.Consumer
import scala.jdk.CollectionConverters.*
import scala.util.Using
import org.eclipse.aether.artifact.DefaultArtifact
import org.eclipse.aether.deployment.DeployRequest
import org.eclipse.aether.repository.RemoteRepository
import org.eclipse.aether.spi.connector.transport.http.HttpTransporterException
import org.eclipse.aether.supplier.{RepositorySystemSupplier, SessionBuilderSupplier}
import org.eclipse.aether.transfer.{AbstractTransferListener, TransferEvent}
import org.eclipse.aether.util.repository.AuthenticationBuilder
import ba.sake.deder.publish.mavenworkerapi.{DeployArtifact, MavenDeployException, MavenDeployWorker}

/** Loaded by `MavenDeployWorkerLoader` in an isolated classloader next to the resolved Maven Resolver JARs.
  *
  * IMPORTANT: this package must only reference the JDK, the Scala standard library, Maven Resolver and
  * `ba.sake.deder.publish.mavenworkerapi`. Any other Deder class is invisible to it at runtime.
  */
final class MavenDeployWorkerImpl extends MavenDeployWorker {

  override def deploy(
      repoId: String,
      repoUrl: String,
      username: String,
      password: String,
      localRepo: Path,
      groupId: String,
      artifactId: String,
      version: String,
      artifacts: java.util.List[DeployArtifact],
      log: Consumer[String]
  ): Unit = {
    val system = new RepositorySystemSupplier().get()
    try {
      val sessionBuilder = new SessionBuilderSupplier(system)
        .get()
        .withLocalRepositoryBaseDirectories(localRepo)
        .setTransferListener(new AbstractTransferListener {
          override def transferInitiated(event: TransferEvent): Unit =
            if event.getRequestType == TransferEvent.RequestType.PUT then
              log.accept(s"Uploading ${event.getResource.getResourceName.split('/').last} ...")
        })
      Using.resource(sessionBuilder.build()) { session =>
        val auth = new AuthenticationBuilder().addUsername(username).addPassword(password).build()
        val repository = new RemoteRepository.Builder(repoId, "default", repoUrl).setAuthentication(auth).build()
        val request = new DeployRequest().setRepository(repository)
        artifacts.asScala.foreach { a =>
          request.addArtifact(new DefaultArtifact(groupId, artifactId, a.classifier, a.extension, version).setPath(a.file))
        }
        try system.deploy(session, request)
        catch {
          case e: Exception =>
            val causes = Iterator.iterate[Throwable](e)(_.getCause).takeWhile(_ != null).toSeq
            val statusCode = causes.collectFirst { case h: HttpTransporterException => h.getStatusCode }.getOrElse(-1)
            throw new MavenDeployException(e.getMessage, statusCode, e)
        }
      }
    } finally system.shutdown()
  }
}
