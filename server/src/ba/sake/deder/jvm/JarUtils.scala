package ba.sake.deder.jvm

import java.io.BufferedOutputStream
import java.io._
import java.nio.charset.StandardCharsets
import java.util.jar._
import scala.collection.mutable
import java.nio.file.{Files, Path}
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import com.eed3si9n.jarjarabrams.{ShadeRule, Shader, ShadeTarget}
import com.typesafe.scalalogging.StrictLogging
import scala.io.Source
import ba.sake.deder.core.{DederException, OTEL}
import scala.util.Using
import scala.util.control.NonFatal
import java.util.zip.Deflater

object JarUtils extends StrictLogging{

  /** For JARs that must not depend on when they were built: 1980-02-01, ZIP files can't have older entries than 1980. */
  val FixedTimestamp: Long = 318211200000L

  // stolen from Mill
  /** Create a JAR file with default inflation level.
    *
    * @param resultJarPath
    *   The final JAR file path
    * @param inputPaths
    *   The input paths resembling the content of the JAR file. Files will be directly included in the root of the
    *   archive, whereas for directories their content is added to the root of the archive.
    * @param manifest
    *   The JAR Manifest
    * @param fileFilter
    *   A filter to support exclusions of selected files
    * @param includeDirs
    *   If `true` the JAR archive will contain directory entries. According to the ZIP specification, directory entries
    *   are not required. In the Java ecosystem, most JARs have directory entries, so including them may reduce
    *   compatibility issues. Directory entry names will result with a trailing `/`.
    * @param timestamp
    *   If specified, this timestamp is used as modification timestamp (mtime) for all entries in the JAR file. Having a
    *   stable timestamp may result in reproducible files, if all other content, including the JAR Manifest, keep
    *   stable.
    */
  def createJar(
      resultJarPath: os.Path,
      inputPaths: Seq[os.Path],
      manifest: JarManifest = JarManifest.Default,
      fileFilter: (os.Path, os.RelPath) => Boolean = (_, _) => true,
      includeDirs: Boolean = true,
      timestamp: Option[Long] = None
  ): Unit = {
    val curTime = timestamp.getOrElse(System.currentTimeMillis())
    def mTime(file: os.Path) = timestamp.getOrElse(os.mtime(file))
    os.makeDir.all(resultJarPath / os.up)
    os.remove.all(resultJarPath)
    val seen = mutable.Set.empty[os.RelPath]
    val _ = seen.add(os.sub / "META-INF/MANIFEST.MF")
    val jarStream = new JarOutputStream(
      new BufferedOutputStream(Files.newOutputStream(resultJarPath.toNIO)),
      manifest.build
    )
    try {
      if (includeDirs) {
        val _ = seen.add(os.sub / "META-INF")
        val entry = new JarEntry("META-INF/")
        entry.setTime(curTime)
        jarStream.putNextEntry(entry)
        jarStream.closeEntry()
      }
      // Note: we only sort each input path, but not the whole archive
      for {
        p <- inputPaths
        if os.exists(p) // e.g. if no classes were compiled..
        (file, mapping) <-
          if (os.isFile(p)) Seq((p, os.sub / p.last))
          else os.walk(p).map(sub => (sub, sub.subRelativeTo(p))).sorted
        if (includeDirs || os.isFile(file)) && !seen(mapping) && fileFilter(p, mapping)
      } {
        val _ = seen.add(mapping)
        val name = mapping.toString() + (if (os.isDir(file)) "/" else "")
        val entry = new JarEntry(name)
        entry.setTime(mTime(file))
        jarStream.putNextEntry(entry)
        if (os.isFile(file)) jarStream.write(os.read.bytes(file))
        jarStream.closeEntry()
      }
    } finally {
      jarStream.close()
    }
  }

  /** Merges the contents of `jarPaths`. The result is a multi-release JAR if any of them is, unless `manifest` says
    * otherwise.
    */
  def mergeJars(resultJarPath: os.Path, jarPaths: Seq[os.Path], manifest: JarManifest, skip: String => Boolean): Unit = {
    val span = OTEL.TRACER.spanBuilder("JarUtils.mergeJars").startSpan()
    val t0 = System.currentTimeMillis()
    val totalSize = jarPaths.map(p => if (os.exists(p)) os.size(p) else 0L).sum
    span.setAttribute("jar.count", jarPaths.size)
    span.setAttribute("jar.totalSizeMB", totalSize / 1024 / 1024)
    logger.info(s"mergeJars: starting with ${jarPaths.size} jars (${totalSize / 1024 / 1024} MB total)")
    try {
      val isMultiRelease = jarPaths.exists(jar => Using.resource(new JarFile(jar.toIO))(_.isMultiRelease))
      val (multiReleaseKey, _) = JarManifest.MultiRelease
      val finalManifest =
        if isMultiRelease && !manifest.main.contains(multiReleaseKey) then manifest.add(JarManifest.MultiRelease)
        else manifest
      val fos = Files.newOutputStream(resultJarPath.toNIO)
      val bos = new BufferedOutputStream(fos, 65536) // 64KB buffer
      val out = new JarOutputStream(bos, finalManifest.build)
      out.setLevel(Deflater.BEST_SPEED) // faster compression at cost of slightly larger output
      val seenEntries = mutable.Set[String]()
      def skipEntry(name: String) = skip(name)
      // map of concatenated files (like services)
      val concatBuffers = mutable.Map[String, ByteArrayOutputStream]()
      for jarPath <- jarPaths do {
        val jin = new JarInputStream(Files.newInputStream(jarPath.toNIO))
        var entry = jin.getNextJarEntry
        while (entry != null) {
          val name = entry.getName
          if skipEntry(name) then {
            ()
          } else if (name.startsWith("META-INF/services/")) {
            // STRATEGY: CONCATENATE (deduplicated by line)
            val baos = concatBuffers.getOrElseUpdate(name, new ByteArrayOutputStream())
            jin.transferTo(baos)
            baos.write("\n".getBytes) // Ensure a newline between merges
          } else if (!seenEntries.contains(name)) {
            // STRATEGY: FIRST-WINS / DEDUPLICATE
            out.putNextEntry(new JarEntry(name))
            jin.transferTo(out)
            out.closeEntry()
            seenEntries += name
          }
          entry = jin.getNextJarEntry
        }
        jin.close()
      }

      // write out all the concatenated files (deduplicated)
      for ((name, baos) <- concatBuffers) {
        val deduped = deduplicateServiceLines(new String(baos.toByteArray, StandardCharsets.UTF_8))
        out.putNextEntry(new JarEntry(name))
        out.write(deduped.getBytes(StandardCharsets.UTF_8))
        out.closeEntry()
      }

      out.close()
    } finally {
      span.end()
    }
    val elapsed = System.currentTimeMillis() - t0
    val resultSize = if (os.exists(resultJarPath)) os.size(resultJarPath) / 1024 / 1024 else 0L
    logger.info(s"mergeJars: completed in ${elapsed}ms, output=${resultSize}MB at $resultJarPath")
  }

  def createAssemblyJar(resultJarPath: os.Path, mergedJar: os.Path, shadeRulesOpt: Option[Seq[ShadeRule]] = None): Unit = {
    val span = OTEL.TRACER.spanBuilder("JarUtils.createAssemblyJar").startSpan()
    val shadeRules = shadeRulesOpt.getOrElse(Seq())
    val t0 = System.currentTimeMillis()
    val inputSize = if (os.exists(mergedJar)) os.size(mergedJar) / 1024 / 1024 else 0L
    span.setAttribute("shade.ruleCount", shadeRules.size)
    span.setAttribute("jar.inputSizeMB", inputSize)
    logger.info(s"createAssemblyJar: starting shade with ${shadeRules.size} rules on ${inputSize}MB jar")
    try {
      Shader.shadeFile(
        shadeRules,
        mergedJar.toNIO,
        resultJarPath.toNIO,
        verbose = false,
        skipManifest = true,
        resetTimestamp = false,
        warnOnDuplicateClass = true
      )
    } finally {
      span.end()
    }
    val elapsed = System.currentTimeMillis() - t0
    val resultSize = if (os.exists(resultJarPath)) os.size(resultJarPath) / 1024 / 1024 else 0L
    logger.info(s"createAssemblyJar: shading completed in ${elapsed}ms, output=${resultSize}MB")

  }

  def parseShadeRules(rulesFile: os.Path): Seq[ShadeRule] =
    try Shader.parseRulesFile(rulesFile.toNIO)
    catch case NonFatal(e) => throw DederException(s"Invalid shade rules file ${rulesFile}: ${e.getMessage}", e)

  /** Deduplicate lines in a META-INF/services/ file.
    * Keeps comments (#) and non-empty unique service provider entries.
    */
  private def deduplicateServiceLines(raw: String): String = {
    val lines = raw.linesIterator.toSeq
    val (comments, entries) = lines.partition(_.startsWith("#"))
    val uniqueEntries = entries.filter(_.nonEmpty).distinct
    (comments ++ uniqueEntries).mkString("\n")
  }

}
