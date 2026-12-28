package ba.sake.deder.deps

import java.net.URI
import java.nio.file.NoSuchFileException
import java.util.concurrent.{CompletableFuture, ConcurrentHashMap}
import java.util.concurrent.locks.ReentrantLock
import scala.annotation.tailrec
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal
import ox.{supervised, forkUser, timeoutOption}
import com.github.blemale.scaffeine.*
import coursierapi.Fetch
import coursierapi.FetchResult
import coursierapi.Dependency as CoursierDependency
import coursierapi.{MavenRepository as CsMavenRepository, Repository as CsRepository}
import dependency.api.ops.*
import ba.sake.deder.{OTEL, ServerNotificationsLogger, CacheStatsRegistry, ErrorMessages}
import ba.sake.deder.ServerNotification
import ba.sake.deder.deps.{DepTree, DepNode, DepConflict}
import com.typesafe.scalalogging.StrictLogging

class DependencyResolver(
    val repositories: Seq[CsRepository],
    cacheRegistry: CacheStatsRegistry
) extends DependencyResolverApi with StrictLogging {

  // In-process cache for resolved file paths, keyed by sorted dependency
  // coordinates. Scoped to this resolver instance, so repos implicitly key
  // the cache: a new project config → new resolver → new cache.
  private val fetchFilesCache: Cache[String, Seq[os.Path]] =
    Scaffeine()
      .recordStats()
      .expireAfterAccess(5.minute)
      .maximumSize(50)
      .build()

  cacheRegistry.register("dep-resolver", fetchFilesCache)

  // Dedupes version listings across modules and concurrent lookups within one `depsUpdates` run. Coursier caches the
  // `maven-metadata.xml` files themselves (24h TTL by default), so this one is kept short.
  private val versionsCache: Cache[String, Seq[String]] =
    Scaffeine()
      .recordStats()
      .expireAfterWrite(1.minute)
      .maximumSize(2000)
      .build()

  cacheRegistry.register("dep-versions", versionsCache)

  /** All versions of `org:name` in the configured repositories. Throws if no repository lists any. */
  def availableVersions(org: String, name: String): Seq[String] =
    versionsCache.get(
      s"$org:$name",
      _ => {
        var versions = coursierapi.Versions.create().withModule(coursierapi.Module.of(org, name))
        if repositories.nonEmpty then versions = versions.withRepositories(repositories*)
        val result = versions.versions()
        val available = result.getMergedListings.getAvailable.asScala.toSeq
        if available.isEmpty then
          result.getErrors.asScala.foreach(e => logger.debug(s"Listing versions of $org:$name in ${e.getKey}: ${e.getValue}"))
          throw RuntimeException("no repository lists any versions")
        available
      }
    )

  private val inFlightFetches = new ConcurrentHashMap[String, CompletableFuture[Unit]]()

  // Serializes fetches that contain changing (SNAPSHOT) dependencies, see doFetch.
  private val changingFetchLock = new ReentrantLock()

  /** Fetches with coursier.
    *
    * Coursier re-downloads a changing artifact (SNAPSHOT) by deleting the cached file and moving the new one in. A
    * concurrent fetch in this JVM can read the cached file in between and fail with a `NoSuchFileException`. So
    * fetches with direct SNAPSHOT dependencies run one at a time, and a fetch that hits that race (e.g. through a
    * transitive SNAPSHOT) is retried once.
    */
  def doFetch(
      coursierDependencies: Seq[CoursierDependency],
      notifications: Option[ServerNotificationsLogger] = None
  ): FetchResult = {
    def attempt(): FetchResult =
      if coursierDependencies.exists(DependencyResolver.isChanging) then {
        changingFetchLock.lockInterruptibly()
        try fetchOnce(coursierDependencies, notifications)
        finally changingFetchLock.unlock()
      } else fetchOnce(coursierDependencies, notifications)
    try attempt()
    catch {
      case NonFatal(e) if DependencyResolver.isConcurrentCacheUpdate(e) =>
        logger.warn(s"Retrying dependency fetch after a concurrent coursier cache update: ${ErrorMessages.describe(e)}")
        attempt()
    }
  }

  protected def fetchOnce(
      coursierDependencies: Seq[CoursierDependency],
      notifications: Option[ServerNotificationsLogger]
  ): FetchResult = {
    val cache = coursierapi.Cache
      .create()
      .withLogger(notifications.map(new DederCoursierLogger(_)).orNull)
    val fetch = Fetch
      .create()
      .withCache(cache)
      .withDependencies(coursierDependencies*)
    if repositories.nonEmpty then fetch.withRepositories(repositories*)
    // Coursier only fetches jar-like artifact types by default; explicitly declared ones like `type=zip`
    // (e.g. `...,classifier=repository,type=zip,ext=zip`) would otherwise resolve to no files.
    val explicitTypes = coursierDependencies
      .flatMap(d => Option(d.getPublication).map(_.getType))
      .filter(t => t.nonEmpty && !DependencyResolver.DefaultArtifactTypes.contains(t))
    if explicitTypes.nonEmpty then
      fetch.withArtifactTypes((DependencyResolver.DefaultArtifactTypes ++ explicitTypes).asJava)
    fetch.fetchResult()
  }

  def doFetchOne(dependency: CoursierDependency): os.Path =
    os.Path(doFetch(Seq(dependency)).getFiles.asScala.head.toPath)

  def fetch(
      dependencies: Seq[Dependency],
      notifications: Option[ServerNotificationsLogger] = None
  ): FetchResult = {
    val coursierDeps = dependencies.map(_.applied.toCs)
    doFetch(coursierDeps, notifications)
  }

  def fetchFiles(
      dependencies: Seq[Dependency],
      notifications: Option[ServerNotificationsLogger] = None
  ): Seq[os.Path] = {
    if dependencies.isEmpty then Seq.empty
    else {
      val coursierDeps = dependencies.map(_.applied.toCs)
      val key = DependencyResolver.depsCacheKey(coursierDeps)

      @tailrec
      def fetchOrWait(): Seq[os.Path] = fetchFilesCache.getIfPresent(key) match {
        case Some(files) => files
        case None =>
          // Waiting inside Caffeine's mapping function pins a carrier on Java 21.
          val finished = new CompletableFuture[Unit]()
          val inFlight = inFlightFetches.putIfAbsent(key, finished)
          if inFlight != null then
            inFlight.get()
            fetchOrWait()
          else {
            try {
              // A previous fetch may have filled the cache before we claimed the key.
              fetchFilesCache.asMap().get(key).getOrElse {
                val span = OTEL.TRACER
                  .spanBuilder("DependencyResolver.fetchFiles")
                  .setAttribute("deps.count", dependencies.size.toLong)
                  .startSpan()
                val files =
                  try doFetch(coursierDeps, notifications).getFiles.asScala.map(f => os.Path(f.toPath)).toSeq
                  finally span.end()
                fetchFilesCache.put(key, files)
                files
              }
            } finally {
              inFlightFetches.remove(key, finished)
              finished.complete(())
            }
          }
      }
      fetchOrWait()
    }
  }

  def fetchFile(dependency: Dependency): os.Path =
    fetchFiles(Seq(dependency)).head

  def fetchSourceFiles(
      dependencies: Seq[Dependency],
      notifications: Option[ServerNotificationsLogger] = None
  ): Seq[os.Path] = {
    if dependencies.isEmpty then return Seq.empty
    val fetchRes = fetch(dependencies, notifications)
    val coursierDeps = fetchRes.getDependencies.asScala.toSeq
    supervised {
      val forks = coursierDeps.map { coursierDep =>
        forkUser {
          val sourceDep = coursierDep.withClassifier("sources").withType("jar")
          try
            timeoutOption(10.seconds) {
              doFetch(Seq(sourceDep))
                .getArtifacts
                .asScala
                .map(_.getValue())
                .filter(_.getName.endsWith("-sources.jar"))
                .map(f => os.Path(f.toPath))
                .toSeq
            }.getOrElse {
              logger.warn(s"[fetchSourceFiles] Timed out fetching sources for ${coursierDep.getModule}")
              Seq.empty[os.Path]
            }
          catch
            case NonFatal(e) =>
              logger.warn(s"[fetchSourceFiles] No sources for ${coursierDep.getModule}: ${e.getMessage}")
              Seq.empty[os.Path]
        }
      }
      forks.flatMap(_.join())
    }
  }

  // used from GraalVM tasks
  def resolveTransitiveCoordinates(
      dependencies: Seq[Dependency],
      notifications: Option[ServerNotificationsLogger] = None
  ): Seq[(String, String, String)] = {
    if dependencies.isEmpty then Seq.empty
    else
      fetch(dependencies, notifications)
        .getDependencies()
        .asScala
        .toSeq
        .map(d => (d.getModule.getOrganization, d.getModule.getName, d.getVersion))
  }

  def buildDepTree(
      dependencies: Seq[Dependency],
      notifications: Option[ServerNotificationsLogger] = None
  ): DepTree = {
    if dependencies.isEmpty then
      emptyDepTree()
    else {
      val coursierDeps = dependencies.map(_.applied.toCs)
      val fetchResult = doFetch(coursierDeps, notifications)

      // Extract resolved deps with file info
      // one entry per module: artifacts that differ only in classifier or type share their transitive dependencies
      val resolvedDeps = fetchResult.getDependencies.asScala.toSeq.distinctBy(d => (d.getModule, d.getVersion))
      val files = fetchResult.getFiles.asScala.map(f => os.Path(f.toPath)).toSeq

      val coordToFile = DependencyResolver.mainArtifactFiles(resolvedDeps, files)

      // For each resolved dep, compute its transitive set by fetching it individually.
      // Coursier uses its local disk cache for POM lookups, so individual fetches are fast.
      val transitiveSetByCoord: Map[String, Set[String]] = resolvedDeps.flatMap { dep =>
        val coord =
          s"${dep.getModule.getOrganization}:${dep.getModule.getName}:${dep.getVersion}"
        val csDep = CoursierDependency.of(dep.getModule.getOrganization, dep.getModule.getName, dep.getVersion)
        try {
          val transitive = doFetch(Seq(csDep))
            .getDependencies
            .asScala
            .map(d => s"${d.getModule.getOrganization}:${d.getModule.getName}:${d.getVersion}")
            .toSet - coord // exclude self
          Some(coord -> transitive)
        } catch {
          case e: Exception =>
            logger.warn(s"Could not resolve transitives for $coord: ${e.getMessage}")
            None
        }
      }.toMap

      // directChildren(D) = trans(D) minus all deps reachable via any intermediary in trans(D).
      // This correctly identifies the immediate (direct) children in the dep graph.
      val directChildrenByCoord: Map[String, Set[String]] = transitiveSetByCoord.map {
        (coord, transitives) =>
          val indirectTransitives = transitives.flatMap(t => transitiveSetByCoord.getOrElse(t, Set.empty))
          coord -> (transitives -- indirectTransitives)
      }

      // Invert directChildren map to get parents for each dep
      val parentMap: Map[String, Seq[String]] = {
        val m = scala.collection.mutable.Map[String, List[String]]()
        for (parentCoord, children) <- directChildrenByCoord do
          for childCoord <- children do
            m.updateWith(childCoord) {
              case None           => Some(List(parentCoord))
              case Some(existing) => Some((parentCoord :: existing).distinct)
            }
        m.view.mapValues(_.toSeq).toMap
      }

      // Build DepNode for each resolved dependency
      val depNodes = resolvedDeps.flatMap { dep =>
        val coord = s"${dep.getModule.getOrganization}:${dep.getModule.getName}:${dep.getVersion}"
        coordToFile.get(coord).map { file =>
          val sizeBytes = if os.exists(file) then os.size(file) else 0L
          DepNode(
            org = dep.getModule.getOrganization,
            name = dep.getModule.getName,
            version = dep.getVersion,
            filePath = file.toString,
            fileSizeBytes = sizeBytes,
            depth = 0,
            parents = parentMap.getOrElse(coord, Seq.empty)
          )
        }
      }

      // Identify version conflicts
      val conflicts = detectConflicts(resolvedDeps, coursierDeps)

      // Calculate total size (unique: sum over root-level deps only to avoid counting shared deps twice)
      val totalSize = depNodes.map(_.fileSizeBytes).sum

      // Direct deps are those in the original dependency list
      val directDepCoords = coursierDeps
        .map(d => s"${d.getModule.getOrganization}:${d.getModule.getName}:${d.getVersion}")
        .toSet
      val rootDeps = depNodes.filter(n => directDepCoords.contains(n.coordinate))

      DepTree(
        module = "unknown",
        allDeps = depNodes,
        rootDeps = rootDeps,
        conflicts = conflicts,
        totalSizeBytes = totalSize,
        totalUniqueSizeBytes = totalSize
      )
    }
  }

  private def detectConflicts(
      resolvedDeps: Seq[coursierapi.Dependency],
      originalDeps: Seq[coursierapi.Dependency]
  ): Seq[DepConflict] = {
    val requestedVersionsByCoord = originalDeps
      .groupBy(d => s"${d.getModule.getOrganization}:${d.getModule.getName}")
      .view
      .mapValues(_.map(_.getVersion).distinct)
      .toMap

    val resolvedVersionByCoord = resolvedDeps
      .groupBy(d => s"${d.getModule.getOrganization}:${d.getModule.getName}")
      .view
      .mapValues(_.head.getVersion)
      .toMap

    (requestedVersionsByCoord.keySet ++ resolvedVersionByCoord.keySet).toSeq.sorted
      .map { coord =>
        val requestedVersions = requestedVersionsByCoord.getOrElse(coord, Seq.empty)
        val resolvedVersion = resolvedVersionByCoord.getOrElse(coord, requestedVersions.headOption.getOrElse(""))

        DepConflict(
          coordinate = coord,
          requestedVersions = requestedVersions.map(_ -> Seq.empty).toMap,
          resolvedVersion = resolvedVersion,
          isConflict = requestedVersions.distinct.length > 1
        )
      }
  }

  private def emptyDepTree(): DepTree =
    DepTree(
      module = "unknown",
      allDeps = Seq.empty,
      rootDeps = Seq.empty,
      conflicts = Seq.empty,
      totalSizeBytes = 0,
      totalUniqueSizeBytes = 0
    )
}

object DependencyResolver {

  /** Coursier's default artifact types (`coursier.core.Resolution.defaultTypes`), kept when adding explicit ones. */
  private[deps] val DefaultArtifactTypes: Set[String] =
    Set("jar", "test-jar", "bundle", "maven-plugin", "eclipse-plugin", "hk2-jar", "orbit", "scala-jar", "klib")

  /** Maps each resolved `org:name:version` to its main artifact file.
    *
    * Coursier's resolved dependencies and fetched files are not index-aligned (they come in different orders, and
    * POM-only dependencies have no file), so files are matched by the Maven repository layout `<org path>/<name>/<version>/<name>-<version>[-classifier].<ext>`,
    * which both the Coursier cache and `~/.m2` use. A classifier-less file wins over e.g. `-sources` or `-javadoc`.
    * Dependencies without a matching file (e.g. POM-only ones) are left out.
    */
  private[deps] def mainArtifactFiles(
      resolvedDeps: Seq[coursierapi.Dependency],
      files: Seq[os.Path]
  ): Map[String, os.Path] = {
    val filesByVersionDir = files.filter(_.segmentCount >= 3).groupBy(f => (f / os.up).segments.toSeq.takeRight(2))
    resolvedDeps.flatMap { dep =>
      val org = dep.getModule.getOrganization
      val name = dep.getModule.getName
      val version = dep.getVersion
      val orgSegments = org.split('.').toSeq
      val candidates = filesByVersionDir
        .getOrElse(Seq(name, version), Seq.empty)
        .filter(f => (f / os.up / os.up / os.up).segments.toSeq.endsWith(orgSegments))
        // `-SNAPSHOT` files can be named with a timestamp instead, e.g. `core-1.0-20260101.120000-1.jar`
        .filter(_.last.startsWith(s"$name-${version.stripSuffix("SNAPSHOT")}"))
      val mainArtifact = candidates
        .find(_.last.startsWith(s"$name-$version."))
        .orElse(candidates.find(f => !f.last.endsWith("-sources.jar") && !f.last.endsWith("-javadoc.jar")))
      mainArtifact.map(f => s"$org:$name:$version" -> f)
    }.toMap
  }

  /** A dependency whose artifacts coursier may re-download in place. */
  private[deder] def isChanging(dependency: CoursierDependency): Boolean = {
    val version = dependency.getVersion
    version.endsWith("SNAPSHOT") || version.startsWith("latest.")
  }

  /** Whether a fetch failed because another fetch replaced a cached file it was reading. */
  private[deder] def isConcurrentCacheUpdate(e: Throwable): Boolean =
    Iterator.iterate(e)(_.getCause).takeWhile(_ != null).take(10).exists(_.isInstanceOf[NoSuchFileException])

  /** Package-visible for tests. */
  private[deder] def depsCacheKey(dependencies: Seq[CoursierDependency]): String =
    dependencies.map(_.toString).sorted.mkString(",")

  /** Assemble the final ordered repo list from user-declared repos + the `includeDefaultRepos` flag.
    *
    *   - `includeDefaultRepos = true`, user repos empty or not → `user ++ Coursier defaults ++ [~/.m2/repository]`.
    *   - `includeDefaultRepos = false`, user repos non-empty → `user`.
    *   - `includeDefaultRepos = false`, user repos empty → throws `IllegalArgumentException`.
    */
  def assembleRepositories(
      userRepoUrls: Seq[String],
      includeDefaultRepos: Boolean
  ): Seq[CsRepository] = {
    if !includeDefaultRepos && userRepoUrls.isEmpty then
      throw new IllegalArgumentException(
        "`includeDefaultRepos = false` requires at least one entry in `repositories`."
      )
    val userRepos = userRepoUrls.map { url =>
      try URI.create(url)
      catch
        case _: IllegalArgumentException =>
          throw new IllegalArgumentException(s"Invalid repository URL: $url")
      CsMavenRepository.of(url)
    }
    if includeDefaultRepos then
      // ~/.m2 last: Maven leaves POMs without their JARs there, and Coursier takes an artifact from the first
      // repository that has its POM. Before Central, such an entry fails the fetch, or drops the JAR silently
      // when the POM's packaging isn't `jar` (e.g. byte-buddy's `bundle`). Last, it only serves what Central
      // lacks, like `publishLocal` output.
      val m2local = CsMavenRepository.of(s"file://${os.home}/.m2/repository")
      userRepos ++ CsRepository.defaults().asScala.toSeq ++ Seq(m2local)
    else userRepos
  }
}

class DederCoursierLogger(
    notifications: ServerNotificationsLogger,
    progressIntervalNanos: Long = 1_000_000_000L,
    nowNanos: () => Long = System.nanoTime
) extends coursierapi.SimpleLogger {
  private val downloadLengthMap = ConcurrentHashMap[String, Long]()
  // Coursier reports progress for every chunk; show at most one line per URL per interval
  private val lastProgressNanos = ConcurrentHashMap[String, java.lang.Long]()
  override def starting(url: String): Unit = {
    // counts as the last progress line, so short downloads only show started/completed
    lastProgressNanos.put(url, nowNanos())
    notifications.add(ServerNotification.logInfo(s"Download started: $url", source = Some("coursier")))
  }
  override def length(url: String, total: Long, alreadyDownloaded: Long, watching: Boolean): Unit = {
    downloadLengthMap.putIfAbsent(url, total)
  }
  override def progress(url: String, downloaded: Long): Unit = {
    val now = nowNanos()
    val shouldLog = lastProgressNanos.compute(
      url,
      (_, last) => if last == null || now - last >= progressIntervalNanos then now else last
    ) == now
    if shouldLog then {
      val length = downloadLengthMap.getOrDefault(url, 0L)
      val percentage = if length > 0 then (downloaded * 100 / length) else 0
      notifications.add(ServerNotification.logInfo(s"Downloading $url ... (${percentage}%)", source = Some("coursier")))
    }
  }
  override def done(url: String, success: Boolean): Unit = {
    lastProgressNanos.remove(url)
    downloadLengthMap.remove(url)
    val status = if success then "completed" else "failed"
    notifications.add(ServerNotification.logInfo(s"Download $status: $url", source = Some("coursier")))
  }
}
