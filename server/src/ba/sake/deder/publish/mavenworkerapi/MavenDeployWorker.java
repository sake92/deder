package ba.sake.deder.publish.mavenworkerapi;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Bridge between the Deder server and Apache Maven Resolver, used to deploy to Maven repositories
 * such as Nexus, Artifactory or GitHub Packages.
 *
 * <p>The implementation is loaded on demand in an isolated classloader together with Maven Resolver,
 * so the server JAR does not have to ship it. Only this package is shared with the server, so
 * signatures must use JDK types and types from this package only.
 */
public interface MavenDeployWorker {

    /**
     * Uploads the artifacts the way {@code mvn deploy} does: checksums, {@code maven-metadata.xml}
     * merged with the remote one, and timestamped file names for SNAPSHOT versions.
     *
     * @param localRepo scratch local repository, used for the metadata downloaded during the deploy
     * @param log receives one line per uploaded file
     * @throws MavenDeployException if the deploy fails
     */
    void deploy(
            String repoId,
            String repoUrl,
            String username,
            String password,
            Path localRepo,
            String groupId,
            String artifactId,
            String version,
            List<DeployArtifact> artifacts,
            Consumer<String> log);
}
