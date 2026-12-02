package ba.sake.deder.client.cli;

import io.avaje.jsonb.JsonType;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public class DederCliClientSocketWriter implements Runnable {

    private final Consumer<String> logger;
    private final AtomicBoolean running;
    private final OutputStream os;
    private final BlockingQueue<ClientMessage> clientMessages;
    private final JsonType<ClientMessage> messageType;

    public DederCliClientSocketWriter(Consumer<String> logger, AtomicBoolean running, OutputStream os, BlockingQueue<ClientMessage> clientMessages, JsonType<ClientMessage> messageType) {
        this.logger = logger;
        this.running = running;
        this.os = os;
        this.clientMessages = clientMessages;
        this.messageType = messageType;
    }

    @Override
    public void run() {
        try {
            writeToServer();
        } catch (InterruptedException e) {
            // exit thread normally
        } catch (ClosedByInterruptException e) {
            // when cancelled with Ctrl+C
        } catch (IOException e) {
            // ignore broken pipe, usually some race condition..
            var message = e.getMessage();
            if (message == null || !message.contains("Broken pipe"))
                throw new UncheckedIOException(e);
        }
    }

    private void writeToServer() throws IOException, InterruptedException {
        while (running.get()) {
            var message = clientMessages.poll(100, TimeUnit.MILLISECONDS);
            if (message == null) {
                continue;
            }
            // newline delimited JSON messages
            var messageJson = messageType.toJson(message);
            logger.accept("Sending message to server: " + messageForLog(message, messageJson));
            os.write((messageJson + '\n').getBytes(StandardCharsets.UTF_8));
            logger.accept("Sent message to server");
        }
    }

    // Env vars often contain secrets (tokens, keys..), never write them to the log file.
    private String messageForLog(ClientMessage message, String messageJson) {
        if (message instanceof ClientMessage.Exec exec) {
            var envCount = exec.envVars() == null ? 0 : exec.envVars().size();
            var redacted = new ClientMessage.Exec(exec.requestId(), exec.args(), java.util.Map.of());
            return messageType.toJson(redacted) + " (" + envCount + " env vars omitted)";
        }
        return messageJson;
    }
}
