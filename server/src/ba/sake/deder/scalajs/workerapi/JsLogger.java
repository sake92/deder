package ba.sake.deder.scalajs.workerapi;

public interface JsLogger {
    void trace(Throwable t);

    void debug(String msg);

    void info(String msg);

    void warn(String msg);

    void error(String msg);

    /** A line the JS runtime printed to stdout. */
    void stdout(String line);

    /** A line the JS runtime printed to stderr. */
    void stderr(String line);
}
