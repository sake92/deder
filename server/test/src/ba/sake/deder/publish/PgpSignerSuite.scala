package ba.sake.deder.publish

import java.util.Base64
import scala.util.Try
import ba.sake.deder.{CacheStatsRegistry, DederException, ServerNotificationsLogger}
import ba.sake.deder.deps.DependencyResolver

/** Signs with Bouncy Castle loaded on demand by [[PgpSignerWorkerLoader]], verified by the `gpg` CLI. */
class PgpSignerSuite extends munit.FunSuite {

  private val passphrase = "deder-test-passphrase"

  private def gpgAvailable = Try(os.proc("gpg", "--version").call(check = false).exitCode == 0).getOrElse(false)

  private def resolver = DependencyResolver(
    DependencyResolver.assembleRepositories(Seq.empty, includeDefaultRepos = true),
    CacheStatsRegistry()
  )

  private val notifications = new ServerNotificationsLogger(_ => ())

  test("signs files with a detached signature that gpg verifies") {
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
      val secretKey = Base64.getEncoder.encodeToString(gpg("--export-secret-keys").out.bytes)

      val files = Seq(tmp / "a.jar", tmp / "a.pom")
      files.foreach(f => os.write(f, s"content of ${f.last}"))
      PgpSigner.signFiles(files, secretKey, passphrase.toCharArray, resolver, notifications)

      files.foreach { f =>
        val signature = f / os.up / s"${f.last}.asc"
        assert(os.read(signature).startsWith("-----BEGIN PGP SIGNATURE-----"), os.read(signature))
        os.proc("gpg", "--batch", "--verify", signature, f).call(env = env, stderr = os.Pipe)
      }
    } finally os.remove.all(tmp)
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
