package ba.sake.deder.config

import java.io.StringWriter
import java.net.URI
import java.util.regex.Pattern
import scala.jdk.CollectionConverters.*
import scala.util.Using
import com.typesafe.scalalogging.StrictLogging
import org.pkl.config.java.ConfigEvaluatorBuilder
import org.pkl.core.{EvaluatorBuilder, SecurityManagers, Version}
import org.pkl.core.http.HttpClient
import org.pkl.core.packages.{PackageResolver, PackageUri}
import org.pkl.core.project.{Project, ProjectDependenciesResolver}

/** The one place where the server configures Pkl evaluators:
  *   - packages (`package://`) are cached on disk in `~/.deder/cache/pkl`, so they are downloaded once and then work
  *     offline
  *   - the `PklProject` next to `deder.pkl` is applied, so `deder.pkl` imports its dependencies as `@name/...`. Its
  *     lock file `PklProject.deps.json` is resolved automatically when it doesn't satisfy `PklProject`, like
  *     `pkl project resolve` does.
  *   - optional HTTP rewrites (package mirrors, testing), `pklHttpRewrites` in `.deder/server.properties`
  */
object PklEvaluators extends StrictLogging {

  val ProjectFileName = "PklProject"
  val DepsFileName = "PklProject.deps.json"

  /** Overridable with system property `deder.pklCacheDir`, for tests against rewritten (fake) package hosts: packages
    * are cached by their original URI, so a fake package would shadow the real one in the shared cache.
    */
  val cacheDir: os.Path = Option(System.getProperty("deder.pklCacheDir"))
    .map(os.Path(_))
    .getOrElse(os.home / ".deder" / "cache" / "pkl")

  @volatile private var httpRewrites: Seq[(URI, URI)] = Seq.empty

  /** Comma-separated `from=to` URI prefix pairs, e.g. `https://sake92.github.io/=http://127.0.0.1:8000/`. */
  def setHttpRewrites(value: String): Unit =
    httpRewrites = parseHttpRewrites(value)

  def builder(projectDir: Option[os.Path]): EvaluatorBuilder =
    configure(EvaluatorBuilder.preconfigured(), projectDir)

  def configBuilder(projectDir: Option[os.Path]): ConfigEvaluatorBuilder = {
    val b = ConfigEvaluatorBuilder.preconfigured()
    configure(b.getEvaluatorBuilder, projectDir)
    b
  }

  /** The Pkl project files in `projectDir` that affect evaluation. */
  def projectFiles(projectDir: os.Path): Seq[os.Path] =
    Seq(projectDir / ProjectFileName, projectDir / DepsFileName).filter(os.exists)

  private def configure(builder: EvaluatorBuilder, projectDir: Option[os.Path]): EvaluatorBuilder = {
    projectDir.map(_ / ProjectFileName).filter(os.exists).foreach { projectFile =>
      val project = Project.loadFromPath(projectFile.toNIO)
      resolveIfStale(project, projectFile)
      builder.applyFromProject(project)
    }
    builder.setModuleCacheDir(cacheDir.toNIO)
    httpClient.foreach(builder.setHttpClient)
    if needsPlainHttp then {
      builder.setAllowedResources((builder.getAllowedResources.asScala ++ Seq(httpPattern)).asJava)
      builder.setAllowedModules((builder.getAllowedModules.asScala ++ Seq(httpPattern)).asJava)
    }
    builder
  }

  /** What `pkl project resolve` does, so users never have to run it. Only when the lock file doesn't satisfy what
    * PklProject declares: resolving may need the network, even when all packages are cached, and file times say
    * nothing after a `git clone` or `git checkout`.
    */
  private def resolveIfStale(project: Project, projectFile: os.Path): Unit = synchronized {
    val depsFile = projectFile / os.up / DepsFileName
    // what PklProject declared when the lock file was last resolved (or first trusted, e.g. after a git clone)
    val declaredFile = projectFile / os.up / ".deder" / "pkl-declared-deps.txt"
    val declared = declaredDeps(project)
    val changed = os.exists(declaredFile) && os.read(declaredFile) != declared
    if changed || !satisfies(depsFile, project) then {
      logger.info(s"Resolving Pkl dependencies of $projectFile")
      val securityManager = SecurityManagers.standard(
        allowed(SecurityManagers.defaultAllowedModules),
        allowed(SecurityManagers.defaultAllowedResources),
        SecurityManagers.defaultTrustLevels,
        project.getProjectDir
      )
      val packageResolver = PackageResolver.getInstance(
        securityManager,
        httpClient.getOrElse(HttpClient.builder().buildLazily()),
        cacheDir.toNIO
      )
      Using.resource(packageResolver) { resolver =>
        val log = StringWriter()
        val deps = ProjectDependenciesResolver(project, resolver, log).resolve()
        val out = java.io.ByteArrayOutputStream()
        deps.writeTo(out)
        if !os.exists(depsFile) || !java.util.Arrays.equals(os.read.bytes(depsFile), out.toByteArray) then
          os.write.over(depsFile, out.toByteArray)
        if log.toString.nonEmpty then logger.info(log.toString)
      }
    }
    if !os.exists(declaredFile) || os.read(declaredFile) != declared then
      os.write.over(declaredFile, declared, createFolders = true)
  }

  private def declaredDeps(project: Project): String = {
    val deps = project.getDependencies
    val remote = deps.getRemoteDependencies.asScala.toSeq.map((name, d) => s"$name=${d.getPackageUri}")
    val local = deps.getLocalDependencies.asScala.toSeq.map((name, d) => s"$name=local:${d.getMyPackageUri}")
    (remote ++ local).sorted.mkString("\n")
  }

  /** Whether the lock file has every declared dependency, in the same major version and at least the declared one. */
  private[config] def satisfies(depsFile: os.Path, project: Project): Boolean =
    os.exists(depsFile) && {
      val resolved = PklProjectChecks.resolved(depsFile)
      def has(uri: PackageUri, local: Boolean): Boolean = {
        val path = uri.getUri.getAuthority + uri.getPathWithoutVersion
        val declared = uri.getVersion
        resolved.exists { r =>
          val version = Version.parseOrNull(r.version)
          r.path == path && r.local == local && version != null && version.getMajor == declared.getMajor &&
          (local || version.compareTo(declared) >= 0)
        }
      }
      val deps = project.getDependencies
      deps.getRemoteDependencies.values.asScala.forall(d => has(d.getPackageUri, local = false)) &&
      deps.getLocalDependencies.values.asScala.forall(d => has(d.getMyPackageUri, local = true))
    }

  private val httpPattern = Pattern.compile("http:")

  private def allowed(defaults: java.util.List[Pattern]): java.util.List[Pattern] =
    if needsPlainHttp then (defaults.asScala ++ Seq(httpPattern)).asJava else defaults

  // Pkl refuses plain http: even when a rewrite targets it, unless it is allowed explicitly
  private def needsPlainHttp: Boolean = httpRewrites.exists(_._2.getScheme == "http")

  private def httpClient: Option[HttpClient] =
    Option.when(httpRewrites.nonEmpty) {
      val http = HttpClient.builder()
      httpRewrites.foreach((from, to) => http.addRewrite(from, to))
      http.buildLazily()
    }

  private[config] def parseHttpRewrites(value: String): Seq[(URI, URI)] =
    value.split(',').toSeq.map(_.trim).filter(_.nonEmpty).map { pair =>
      pair.split("=", 2) match {
        case Array(from, to) => URI.create(from.trim) -> URI.create(to.trim)
        case _ => throw IllegalArgumentException(s"Invalid pklHttpRewrites entry '$pair', expected from=to")
      }
    }
}
