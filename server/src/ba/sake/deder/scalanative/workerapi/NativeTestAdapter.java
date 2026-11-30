package ba.sake.deder.scalanative.workerapi;

import java.util.List;
import sbt.testing.Framework;

public interface NativeTestAdapter extends AutoCloseable {

    /**
     * Loads frameworks from the native test binary. Result has one entry per input name list,
     * {@code null} when that framework is not available.
     */
    List<Framework> loadFrameworks(List<List<String>> frameworkNames);

    @Override
    void close();
}
