package ba.sake.deder.scalajs.workerapi;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Linker inputs, using JDK types and this package only (see {@link ScalaJsWorker}).
 *
 * @param testModule link with the Scala.js test adapter initializer instead of {@code mainClass}
 */
public record JsLinkRequest(
        List<Path> classPath,
        Path outputDir,
        JsLinkMode linkMode,
        boolean testModule,
        Optional<String> mainClass,
        JsModuleKind moduleKind,
        JsModuleSplitStyle moduleSplitStyle,
        List<String> smallModulesFor,
        JsESVersion esVersion,
        boolean sourceMap,
        boolean optimizer,
        boolean minify,
        boolean productionMode,
        String jsHeader,
        boolean prettyPrint,
        String jsOutputPattern,
        boolean avoidClasses,
        boolean avoidLetsAndConsts,
        boolean checkIR,
        Optional<String> relativizeSourceMapBase,
        boolean batchMode,
        int maxConcurrentWrites,
        boolean allowBigIntsForLongs,
        boolean experimentalUseWebAssembly) {}
