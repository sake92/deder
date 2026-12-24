package ba.sake.deder.publish.pgpworker

import java.io.ByteArrayInputStream
import java.nio.file.{Files, Path}
import java.time.{Instant, ZoneOffset}
import java.util.{Base64, HexFormat}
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
    val signingKeys = for {
      ring <- pgpSec.getKeyRings.asScala.toSeq
      key <- ring.getSecretKeys.asScala if key.isSigningKey
    } yield SigningKey(key, ring.getPublicKey)
    val now = Instant.now()
    // take the first signing key that has not expired, Bouncy Castle itself signs with expired ones too
    signingKeys.find(_.expiresAt.forall(_.isAfter(now))).map(_.key).getOrElse {
      throw IllegalArgumentException(
        signingKeys.headOption.fold("No signing key found in the provided PGP secret key!")(expiredMessage)
      )
    }
  }

  private def expiredMessage(signingKey: SigningKey): String = {
    val keyId = f"${signingKey.primary.getKeyID}%016X"
    val fingerprint = HexFormat.of().withUpperCase().formatHex(signingKey.primary.getFingerprint)
    val expiredOn = signingKey.expiresAt.fold("")(at => s" on ${at.atZone(ZoneOffset.UTC).toLocalDate}")
    s"""PGP key ${keyId} expired${expiredOn}, according to the provided PGP secret key.
       |Extend it with `gpg --quick-set-expire ${fingerprint} 2y`, publish the public key again,
       |and update the PGP secret with a new export of the secret key.
       |See https://sake92.github.io/deder/howtos/ci-release.html#extend-an-expired-key""".stripMargin
  }

  /** @param primary
    *   primary key of the key's ring, its expiry applies to the subkeys too
    */
  private class SigningKey(val key: PGPSecretKey, val primary: PGPPublicKey) {
    val expiresAt: Option[Instant] = Seq(primary, key.getPublicKey).flatMap { publicKey =>
      // 0 means that it never expires
      Option.when(publicKey.getValidSeconds > 0)(
        publicKey.getCreationTime.toInstant.plusSeconds(publicKey.getValidSeconds)
      )
    }.minOption
  }
}
