package ba.sake.deder.scalanative.workerapi;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** Linker inputs, using JDK types only (see {@link ScalaNativeWorker}). */
public record NativeLinkRequest(
        List<Path> classPath,
        Path outputDir,
        String moduleName,
        Optional<String> mainClass,
        String gc,
        String mode,
        Optional<Boolean> multithreading,
        String lto,
        boolean embedResources,
        boolean linkStubs,
        boolean check,
        boolean checkFatalWarnings,
        boolean optimize,
        Optional<String> targetTriple,
        List<String> extraLinkingOptions,
        List<String> extraCompileOptions,
        List<String> cOptions,
        List<String> cppOptions,
        List<String> resourceIncludePatterns,
        List<String> resourceExcludePatterns) {}
