package ba.sake.deder.scalajs.workerapi;

import java.util.List;
import sbt.testing.Framework;

public interface JsTestAdapter extends AutoCloseable {

    /**
     * Loads frameworks from the linked JS. Result has one entry per input name list, {@code null}
     * when that framework is not available.
     */
    List<Framework> loadFrameworks(List<List<String>> frameworkNames);

    @Override
    void close();
}
