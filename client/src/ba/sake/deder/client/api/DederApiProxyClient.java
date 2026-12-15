package ba.sake.deder.client.api;

import java.io.*;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.AsynchronousCloseException;
import java.nio.channels.Channels;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import ba.sake.deder.client.DederClient;

/**
 * `deder api`: connects stdin/stdout to the Deder Tooling Protocol socket (JSON-RPC 2.0, one message per line), so
 * scripts and agents can use it without Unix socket support. See docs/content/reference/tooling-protocol.md.
 */
public class DederApiProxyClient implements DederClient {

    private final Path logFile;
    private Thread serverWriteThread;
    private Thread serverReadThread;

    public DederApiProxyClient(Path logFile) {
        this.logFile = logFile;
    }

    @Override
    public void start() throws IOException {
        var address = UnixDomainSocketAddress.of(Path.of(".deder/server-tooling.sock"));
        log("Connecting to server...");
        try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.connect(address);
            log("Connected with server!");
            serverWriteThread = Thread.ofVirtual().name("DederApiServerWriteThread").start(() -> {
                try {
                    System.in.transferTo(Channels.newOutputStream(channel));
                    // stdin ended (e.g. piped requests): stop sending, the server answers what is in flight and
                    // then closes the connection, which ends the read thread
                    log("Client input stream ended, half-closing connection.");
                    channel.shutdownOutput();
                } catch (IOException e) {
                    if (!isExpectedShutdown(e)) {
                        log("Error occurred while writing to server: " + e.getMessage());
                    }
                }
            });
            serverReadThread = Thread.ofVirtual().name("DederApiServerReadThread").start(() -> {
                try {
                    Channels.newInputStream(channel).transferTo(System.out);
                    System.out.flush();
                } catch (IOException e) {
                    if (!isExpectedShutdown(e)) {
                        log("Error occurred while reading from server: " + e.getMessage());
                    }
                }
                log("Server output stream ended.");
            });
            serverReadThread.join();
            log("Server disconnected");
            serverWriteThread.interrupt();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public void stop(boolean isCancel) throws Exception {
        if (serverWriteThread == null || serverReadThread == null) {
            return; // didn't connect at all
        }
        serverWriteThread.interrupt();
        serverReadThread.interrupt();
        serverWriteThread.join(1000);
        serverReadThread.join(1000);
    }

    private void log(String message) {
        try {
            Files.writeString(logFile, message + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private boolean isExpectedShutdown(IOException e) {
        return e instanceof ClosedByInterruptException
                || e instanceof AsynchronousCloseException
                || e.getCause() instanceof ClosedByInterruptException
                || e.getCause() instanceof AsynchronousCloseException;
    }
}
