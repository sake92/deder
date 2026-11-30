package ba.sake.deder.scalajs.workerapi;

public enum JsLinkMode {
    /** Applies all user settings verbatim. */
    CONFIG,
    /** User settings with development overrides (source maps, no optimizer/minify). */
    FAST,
    /** User settings with production overrides (optimizer, minify, optimized semantics). */
    FULL
}
