package ba.sake.deder.publish.pgpworkerapi;

import java.nio.file.Path;

/**
 * Bridge between the Deder server and Bouncy Castle PGP signing.
 *
 * <p>The implementation is loaded on demand in an isolated classloader together with Bouncy Castle,
 * so the server JAR does not have to ship it. Only this package is shared with the server, so
 * signatures must use JDK types only.
 */
public interface PgpSignerWorker {

    /**
     * Writes an ASCII-armored detached signature of {@code inputFile} to {@code signatureFile}.
     *
     * @param secretKeyBase64 Base64 encoded PGP secret key ring (output of {@code gpg --export-secret-keys | base64})
     * @throws IllegalArgumentException if the key ring contains no signing key
     */
    void signFile(Path inputFile, Path signatureFile, String secretKeyBase64, char[] passphrase);
}
