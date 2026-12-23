package ba.sake.deder.publish.mavenworkerapi;

import java.nio.file.Path;

/**
 * One file of a deploy.
 *
 * @param classifier e.g. {@code sources}, or an empty string for the main artifact
 * @param extension e.g. {@code jar} or {@code pom}
 */
public record DeployArtifact(Path file, String classifier, String extension) {}
