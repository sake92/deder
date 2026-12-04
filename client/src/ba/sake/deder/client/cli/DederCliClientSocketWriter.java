package ba.sake.deder.client.cli;

import io.avaje.jsonb.JsonType;
import io.avaje.jsonb.Jsonb;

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
            logger.accept("Sending message to server: " + messageForLog(messageJson));
            os.write((messageJson + '\n').getBytes(StandardCharsets.UTF_8));
            logger.accept("Sent message to server");
        }
    }

    // Env vars often contain secrets (tokens, keys..), never write them to the log file.
    private static final JsonType<Object> JSON_OBJECT = Jsonb.builder().build().type(Object.class);

    private String messageForLog(String messageJson) {
        var jsonObject = JSON_OBJECT.fromJson(messageJson);
        if (jsonObject instanceof java.util.Map<?, ?> fields && fields.get("envVars") instanceof java.util.Map<?, ?> env) {
            var redacted = new java.util.LinkedHashMap<Object, Object>(fields);
            redacted.remove("envVars");
            return JSON_OBJECT.toJson(redacted) + " (" + env.size() + " env vars omitted)";
        }
        return messageJson;
    }
}
