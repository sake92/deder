package ba.sake.deder.scalajs.workerapi;

import java.nio.file.Path;
import java.util.List;

/**
 * Bridge between the Deder server and the Scala.js linker / test adapter.
 *
 * <p>The implementation is loaded in an isolated classloader together with the linker version
 * matching the module's {@code scalaJsVersion}. Only this package and {@code sbt.testing.*} are
 * shared with the server, so signatures must use JDK types only.
 */
public interface ScalaJsWorker {

    /** Links IR into JS and returns the public module file names, relative to the output dir. */
    List<String> link(JsLinkRequest request, JsLogger logger);

    /** Starts a Node.js test adapter for the linked {@code jsFile}. Caller must close it. */
    JsTestAdapter testAdapter(Path jsFile, JsModuleKind moduleKind, JsLogger logger);
}
