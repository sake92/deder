package ba.sake.deder.client.bsp;

import java.io.*;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.AsynchronousCloseException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import ba.sake.deder.client.DederClient;

// just stream stdin/stdout ...
public class DederBspProxyClient implements DederClient {

	private Path logFile;
	private Thread serverWriteThread;
	private Thread serverReadThread;

	public DederBspProxyClient(Path logFile) {
		this.logFile = logFile;
	}

	@Override
	public void start() throws IOException {
		var socketPath = Path.of(".deder/server-bsp.sock");
		var address = UnixDomainSocketAddress.of(socketPath);
		log("Connecting to server...");
		try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
			var connected = channel.connect(address);
			log("Connected with server!");
            serverWriteThread = Thread.ofVirtual().name("DederBspServerWriteThread").start(() -> {
                try {
                    var os = Channels.newOutputStream(channel);
                    System.in.transferTo(os);
                } catch (IOException e) {
                    if (isExpectedShutdown(e)) {
                        log("BSP client write thread interrupted during shutdown.");
                        return;
                    }
                    log("Error occurred while writing to server: " + e.getMessage());
                    throw new UncheckedIOException(e);
                }
                // The IDE closed our stdin (it went away, possibly without build/shutdown): nobody will read
                // the server's responses anymore, so close the connection; this also ends the read thread.
                log("Client input stream ended, closing connection to server.");
                try {
                    channel.close();
                } catch (IOException e) {
                    log("Error while closing connection to server: " + e.getMessage());
                }
            });
            serverReadThread = Thread.ofVirtual().name("DederBspServerReadThread").start(() -> {
                try {
                    var is = Channels.newInputStream(channel);
                    is.transferTo(System.out);
                } catch (IOException e) {
                    if (isExpectedShutdown(e)) {
                        log("BSP client read thread interrupted during shutdown.");
                        return;
                    }
                    log("Error occurred while reading from server: " + e.getMessage());
                    throw new UncheckedIOException(e);
                }
                log("Server output stream ended, closing client read stream.");
            });
			serverReadThread.join();
			log("Server disconnected"); // channel.read == -1
			// Don't join the write thread: it is usually blocked reading System.in (the IDE keeps it open),
			// which interrupt() can't unblock. It's a virtual (daemon) thread, so it won't keep the JVM alive.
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
