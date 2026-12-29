package ba.sake.deder.publish

import scala.jdk.CollectionConverters.*
import ba.sake.deder.tasks.IsolatedWorkerLoader
import ba.sake.deder.core.{DederException, ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.deps.DependencyResolverApi
import ba.sake.deder.publish.mavenworkerapi.{DeployArtifact, MavenDeployException, MavenDeployWorker}

/** Maven Resolver is only needed when publishing to a `MavenRepo`, so it is resolved on first use instead of shipping
  * in the server JAR, see [[IsolatedWorkerLoader]].
  */
object MavenDeployWorkerLoader
    extends IsolatedWorkerLoader[MavenDeployWorker](
      toolName = "Maven Resolver",
      // Must match `versions.mavenResolver` in Deder's own `deder.pkl` (the version the worker is compiled against).
      baselineVersion = "2.0.27",
      compatibleSegments = 2,
      implClassName = "ba.sake.deder.publish.mavenworker.MavenDeployWorkerImpl",
      sharedPrefixes = Seq("ba.sake.deder.publish.mavenworkerapi."),
      toolDependencies = version =>
        Seq(
          s"org.apache.maven.resolver:maven-resolver-supplier-mvn3:$version",
          // Maven Resolver logs through SLF4J; without a provider SLF4J prints a warning to stderr
          "org.slf4j:slf4j-nop:2.0.17"
        )
    )

/** Deploys to any Maven repository (Nexus, Artifactory, GitHub Packages...) the way `mvn deploy` does: checksums,
  * `maven-metadata.xml` merged with the remote one, timestamped SNAPSHOT file names. Some repositories (e.g. Nexus 3)
  * do not generate the metadata themselves, and tools that list versions need it.
  */
object MavenDeployer {

  def deploy(
      repoId: String,
      repoUrl: String,
      username: String,
      password: String,
      pom: PomSettings,
      files: Seq[os.Path],
      localRepo: os.Path,
      dependencyResolver: DependencyResolverApi,
      notifications: ServerNotificationsLogger,
      moduleId: String
  ): Unit = {
    val worker = MavenDeployWorkerLoader.loadBaseline(dependencyResolver, notifications)
    val artifacts = files.map(deployArtifact(pom, _))
    os.remove.all(localRepo)
    os.makeDir.all(localRepo)
    notifications.add(ServerNotification.logInfo(s"Publishing to ${repoUrl} ...", moduleId))
    try
      worker.deploy(
        repoId,
        repoUrl,
        username,
        password,
        localRepo.toNIO,
        pom.groupId,
        pom.artifactId,
        pom.version,
        artifacts.asJava,
        line => notifications.add(ServerNotification.logInfo(line, moduleId))
      )
    catch {
      case e: MavenDeployException =>
        throw DederException(PublishErrors.httpFailure(repoId, repoUrl, e.statusCode, e.getMessage))
    }
    notifications.add(
      ServerNotification.logInfo(
        s"Successfully published ${pom.groupId}:${pom.artifactId}:${pom.version} to ${repoUrl}",
        moduleId
      )
    )
  }

  /** `lib_3-1.0.0-sources.jar` => classifier `sources`, extension `jar` */
  private[publish] def deployArtifact(pom: PomSettings, file: os.Path): DeployArtifact = {
    val prefix = s"${pom.artifactId}-${pom.version}"
    val name = file.last
    if !name.startsWith(prefix) then
      throw DederException(s"Cannot publish ${name}: expected a file name starting with ${prefix}")
    val rest = name.stripPrefix(prefix)
    val extension = file.ext
    val classifier = rest.stripSuffix(s".$extension").stripPrefix("-")
    DeployArtifact(file.toNIO, classifier, extension)
  }
}

object PublishErrors {

  /** Explains the common HTTP failures of a publish, keeping the repository's own message. */
  def httpFailure(repoId: String, repoUrl: String, statusCode: Int, detail: String): String = {
    val hint = statusCode match {
      case 401 =>
        s"Authentication failed for repository '${repoId}' (${repoUrl}). Check its credentials: the " +
          s"${CredentialsResolver.envVarName(repoId, "username")} and ${CredentialsResolver.envVarName(repoId, "password")} " +
          "environment variables, or the entry for it in ~/.deder/credentials.pkl."
      case 403 =>
        s"Repository '${repoId}' (${repoUrl}) refused the upload: the user may lack deploy permission, " +
          "or the repository does not accept this version (e.g. a release version in a snapshots repository)."
      case 400 | 409 =>
        s"Repository '${repoId}' (${repoUrl}) rejected the upload. Release versions usually cannot be published twice: " +
          "bump the version."
      case _ =>
        s"Publishing to repository '${repoId}' (${repoUrl}) failed."
    }
    val cleanDetail = Option(detail).map(_.trim).filter(_.nonEmpty)
    hint + cleanDetail.map(d => s"\n${d}").getOrElse("")
  }
}
