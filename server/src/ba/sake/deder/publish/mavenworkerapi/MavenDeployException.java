package ba.sake.deder.publish.mavenworkerapi;

/** A failed deploy. {@code statusCode} is the HTTP status of the failed request, or -1 if there was none. */
public final class MavenDeployException extends RuntimeException {

    private final int statusCode;

    public MavenDeployException(String message, int statusCode, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    public int statusCode() {
        return statusCode;
    }
}
