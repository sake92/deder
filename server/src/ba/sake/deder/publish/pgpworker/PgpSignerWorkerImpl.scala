package ba.sake.deder.publish.pgpworker

import java.io.ByteArrayInputStream
import java.nio.file.{Files, Path}
import java.util.Base64
import scala.jdk.CollectionConverters.*
import scala.util.Using
import org.bouncycastle.bcpg.{ArmoredOutputStream, HashAlgorithmTags}
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openpgp.*
import org.bouncycastle.openpgp.operator.jcajce.*
import ba.sake.deder.publish.pgpworkerapi.PgpSignerWorker

/** Loaded by `PgpSignerWorkerLoader` in an isolated classloader next to the resolved Bouncy Castle JARs.
  *
  * IMPORTANT: this package must only reference the JDK, the Scala standard library, Bouncy Castle and
  * `ba.sake.deder.publish.pgpworkerapi`. Any other Deder class is invisible to it at runtime.
  */
final class PgpSignerWorkerImpl extends PgpSignerWorker {

  // Passed explicitly instead of `Security.addProvider`: a JVM-wide provider would pin this classloader.
  private val provider = new BouncyCastleProvider()

  override def signFile(inputFile: Path, signatureFile: Path, secretKeyBase64: String, passphrase: Array[Char]): Unit = {
    val secretKey = loadSecretKey(secretKeyBase64)
    val privateKey = secretKey.extractPrivateKey(
      new JcePBESecretKeyDecryptorBuilder().setProvider(provider).build(passphrase)
    )
    val signatureGenerator = new PGPSignatureGenerator(
      new JcaPGPContentSignerBuilder(secretKey.getPublicKey.getAlgorithm, HashAlgorithmTags.SHA256).setProvider(provider)
    )
    signatureGenerator.init(PGPSignature.BINARY_DOCUMENT, privateKey)

    // detached signature generation
    Using.resources(new ArmoredOutputStream(Files.newOutputStream(signatureFile)), Files.newInputStream(inputFile)) {
      (out, in) =>
        val buffer = new Array[Byte](8192)
        var len = 0
        while ({ len = in.read(buffer); len != -1 }) {
          signatureGenerator.update(buffer, 0, len)
        }
        signatureGenerator.generate().encode(out)
    }
  }

  private def loadSecretKey(base64Key: String): PGPSecretKey = {
    // MIME: GNU `base64` wraps lines unless given `-w0`, and secrets pasted from it keep the line breaks
    val decodedBytes = Base64.getMimeDecoder.decode(base64Key.trim)
    val decoderStream = PGPUtil.getDecoderStream(new ByteArrayInputStream(decodedBytes))
    val pgpSec = new PGPSecretKeyRingCollection(decoderStream, new JcaKeyFingerprintCalculator())
    // take the first signing key
    pgpSec.getKeyRings.asScala
      .flatMap(_.getSecretKeys.asScala.find(_.isSigningKey))
      .nextOption()
      .getOrElse(throw IllegalArgumentException("No signing key found in the provided PGP secret key!"))
  }
}
