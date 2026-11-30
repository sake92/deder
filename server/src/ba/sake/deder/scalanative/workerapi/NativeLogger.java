package ba.sake.deder.scalanative.workerapi;

public interface NativeLogger {
    void trace(Throwable t);

    void debug(String msg);

    void info(String msg);

    void warn(String msg);

    void error(String msg);
}
