package ba.sake.deder.publish

import java.util.Base64
import scala.util.Properties
import ba.sake.deder.core.{CacheStatsRegistry, DederException, ExecutableUtils, ServerNotificationsLogger}
import ba.sake.deder.deps.DependencyResolver

/** Signs with Bouncy Castle loaded on demand by [[PgpSignerWorkerLoader]], verified by the `gpg` CLI. */
class PgpSignerSuite extends munit.FunSuite {

  private val passphrase = "deder-test-passphrase"

  /** The `gpg` CLI with its own home directory. */
  private class Gpg(val dir: os.Path) {
    // short names: gpg-agent's sockets are in here, and macOS limits socket paths to 104 characters
    private val home = dir / "g"
    os.makeDir(home, "rwx------")
    private val env = Map("GNUPGHOME" -> home.toString)

    def apply(args: String*): os.CommandResult =
      os.proc("gpg", "--batch", "--pinentry-mode", "loopback", "--passphrase", passphrase, args)
        .call(env = env, stderr = os.Pipe)
  }

  private var gpgDirs = Seq.empty[os.Path]

  private def newGpg(): Gpg = {
    // the gpg of Git for Windows, which is the one on GitHub runners, fails with "No agent running"
    assume(!Properties.isWin, "gpg can't start its agent on Windows")
    assume(gpgAvailable, "gpg is not installed")
    val dir = os.temp.dir(prefix = "pgp-")
    gpgDirs ++= Seq(dir)
    Gpg(dir)
  }

  override def afterEach(context: AfterEach): Unit = {
    gpgDirs.foreach(os.remove.all(_))
    gpgDirs = Seq.empty
  }

  private def gpgAvailable = ExecutableUtils.findOnPath("gpg").isDefined

  private def resolver = DependencyResolver(
    DependencyResolver.assembleRepositories(Seq.empty, includeDefaultRepos = true),
    CacheStatsRegistry()
  )

  private val notifications = new ServerNotificationsLogger(_ => ())

  test("signs files with a detached signature that gpg verifies") {
    val gpg = newGpg()
    val tmp = gpg.dir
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
      gpg("--verify", signature.toString, f.toString)
    }
  }

  test("an expired key is refused until it is extended") {
    val gpg = newGpg()
    val tmp = gpg.dir
    def exportKeys(ids: String*) =
      Base64.getEncoder.encodeToString(gpg((Seq("--export-secret-keys") ++ ids)*).out.bytes)
    def fingerprint(email: String) =
      gpg("--with-colons", "--list-keys", email).out.lines().find(_.startsWith("fpr:")).get.split(":")(9)

    gpg(
      "--faked-system-time",
      "20200101T120000",
      "--quick-generate-key",
      "Expired <expired@example.com>",
      "ed25519",
      "sign",
      "1d"
    )
    val expired = fingerprint("expired@example.com")
    val file = tmp / "a.jar"
    val signature = tmp / "a.jar.asc"
    os.write(file, "content")
    def sign(secretKey: String) =
      PgpSigner.signFiles(Seq(file), secretKey, passphrase.toCharArray, resolver, notifications)
    def signedBy() =
      gpg("--status-fd", "1", "--verify", signature.toString, file.toString).out
        .lines()
        .find(_.contains(" VALIDSIG "))
        .get
        .split(" ")(2)

    val e = intercept[DederException](sign(exportKeys(expired)))
    assert(e.getMessage.contains(s"${expired.takeRight(16)} expired on 2020-01-02"), e.getMessage)
    assert(e.getMessage.contains(s"gpg --quick-set-expire $expired 2y"), e.getMessage)
    assert(!os.exists(signature))

    // another key in the same export is still valid
    gpg("--quick-generate-key", "Valid <valid@example.com>", "ed25519", "sign", "1y")
    val valid = fingerprint("valid@example.com")
    sign(exportKeys(expired, valid))
    assertEquals(signedBy(), valid)

    // the fix suggested in the error message
    gpg("--quick-set-expire", expired, "2y")
    sign(exportKeys(expired))
    assertEquals(signedBy(), expired)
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
