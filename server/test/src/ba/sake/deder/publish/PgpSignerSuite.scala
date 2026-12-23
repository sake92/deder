package ba.sake.deder.publish

import java.util.Base64
import scala.util.Properties
import ba.sake.deder.{CacheStatsRegistry, DederException, ExecutableUtils, ServerNotificationsLogger}
import ba.sake.deder.deps.DependencyResolver

/** Signs with Bouncy Castle loaded on demand by [[PgpSignerWorkerLoader]], verified by the `gpg` CLI. */
class PgpSignerSuite extends munit.FunSuite {

  private val passphrase = "deder-test-passphrase"

  private def gpgAvailable = ExecutableUtils.findOnPath("gpg").isDefined

  private def resolver = DependencyResolver(
    DependencyResolver.assembleRepositories(Seq.empty, includeDefaultRepos = true),
    CacheStatsRegistry()
  )

  private val notifications = new ServerNotificationsLogger(_ => ())

  test("signs files with a detached signature that gpg verifies") {
    // the gpg of Git for Windows, which is the one on GitHub runners, fails with "No agent running"
    assume(!Properties.isWin, "gpg can't start its agent on Windows")
    assume(gpgAvailable, "gpg is not installed")
    val tmp = os.temp.dir(prefix = "deder-pgp-")
    try {
      val gnupgHome = tmp / "gnupg"
      os.makeDir(gnupgHome, "rwx------")
      val env = Map("GNUPGHOME" -> gnupgHome.toString)
      def gpg(args: String*) =
        os.proc("gpg", "--batch", "--pinentry-mode", "loopback", "--passphrase", passphrase, args)
          .call(env = env, stderr = os.Pipe)
      gpg("--quick-generate-key", "Deder Test <deder-test@example.com>", "ed25519", "sign", "never")
      val secretKeyBytes = gpg("--export-secret-keys").out.bytes
      val secretKey = Base64.getEncoder.encodeToString(secretKeyBytes)

      val files = Seq(tmp / "a.jar", tmp / "a.pom")
      files.foreach(f => os.write(f, s"content of ${f.last}"))
      PgpSigner.signFiles(files, secretKey, passphrase.toCharArray, resolver, notifications)
      // like GNU `base64` without `-w0`: wrapped lines
      val wrappedSecretKey = Base64.getMimeEncoder.encodeToString(secretKeyBytes)
      assert(wrappedSecretKey.contains("\r\n"))
      PgpSigner.signFiles(files, wrappedSecretKey, passphrase.toCharArray, resolver, notifications)

      files.foreach { f =>
        val signature = f / os.up / s"${f.last}.asc"
        assert(os.read(signature).startsWith("-----BEGIN PGP SIGNATURE-----"), os.read(signature))
        os.proc("gpg", "--batch", "--verify", signature, f).call(env = env, stderr = os.Pipe)
      }
    } finally os.remove.all(tmp)
  }

  test("a key with wrapped base64 lines is decoded") {
    val wrapped = Base64.getMimeEncoder.encodeToString(Array.fill[Byte](100)(0))
    assert(wrapped.contains("\r\n"))
    val file = os.temp("content")
    try {
      val e = intercept[DederException](
        PgpSigner.signFiles(Seq(file), wrapped, passphrase.toCharArray, resolver, notifications)
      )
      // past base64 decoding: it fails on the (not a) key ring instead
      assert(!e.getMessage.contains("Illegal base64 character"), e.getMessage)
    } finally os.remove(file)
  }

  test("a key ring without a signing key is reported as a DederException") {
    val notAKeyRing = Base64.getEncoder.encodeToString(Array.emptyByteArray)
    val file = os.temp("content")
    try {
      val e = intercept[DederException](
        PgpSigner.signFiles(Seq(file), notAKeyRing, passphrase.toCharArray, resolver, notifications)
      )
      assert(e.getMessage.contains("No signing key"), e.getMessage)
    } finally os.remove(file)
  }
}
