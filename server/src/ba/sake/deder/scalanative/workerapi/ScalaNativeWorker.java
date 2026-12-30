package ba.sake.deder.scalanative.workerapi;

import java.nio.file.Path;

/**
 * Bridge between the Deder server and Scala Native {@code tools}/{@code test-runner}.
 *
 * <p>The implementation is loaded in an isolated classloader together with the {@code tools} version
 * matching the module's {@code scalaNativeVersion}. Only this package and {@code sbt.testing.*} are
 * shared with the server, so signatures must use JDK types only.
 */
public interface ScalaNativeWorker {

    /** Links NIR into a native binary and returns its path. */
    Path link(NativeLinkRequest request, NativeLogger logger);

    /** Starts a test adapter for an already linked test binary. Caller must close it. */
    NativeTestAdapter testAdapter(Path binaryFile, NativeLogger logger);
}
