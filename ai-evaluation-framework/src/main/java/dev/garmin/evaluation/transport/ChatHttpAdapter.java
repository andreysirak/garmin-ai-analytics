package dev.garmin.evaluation.transport;

import com.fasterxml.jackson.databind.JsonNode;
import dev.garmin.evaluation.core.Json;
import dev.garmin.evaluation.core.TrialRunner;

import java.io.IOException;
import java.util.UUID;

public record ChatHttpAdapter(LoopbackHttp http) implements TrialRunner.Exchange {
    public JsonNode request(String question) {
        return Json.object().put("message", question);
    }

    @Override
    public JsonNode send(JsonNode request) throws IOException, InterruptedException {
        var created = http.exchange("POST", "/api/conversations", null, null);
        if (created.status() != 201) {
            throw new LoopbackHttp.InvalidResponseException("Expected conversation creation");
        }
        String id = created.body().path("id").asText();
        try {
            if (!UUID.fromString(id).toString().equals(id)) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException failure) {
            throw new LoopbackHttp.InvalidResponseException("Invalid conversation ID");
        }
        var cookies = created.cookies().stream()
                .map(value -> value.split(";", 2)[0])
                .filter(value -> value.matches("GARMIN_CHAT_SESSION=[A-Za-z0-9+/=_-]+"))
                .toList();
        if (cookies.size() != 1) {
            throw new LoopbackHttp.InvalidResponseException("Expected one conversation session cookie");
        }
        String cookie = cookies.getFirst();
        String path = "/api/conversations/" + id;
        JsonNode response;
        try {
            var submission = Json.object().put("message", request.path("message").asText())
                    .put("requestId", UUID.randomUUID().toString());
            var sent = http.exchange("POST", path + "/messages", submission, cookie);
            if (sent.status() != 200 || sent.body() == null) {
                throw new LoopbackHttp.InvalidResponseException("Expected conversation answer");
            }
            response = sent.body();
        } catch (InterruptedException failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            try {
                delete(path, cookie);
            } catch (IOException cleanupFailure) {
                throw new CleanupException(failure, cleanupFailure);
            } catch (InterruptedException cleanupFailure) {
                cleanupFailure.addSuppressed(failure);
                throw cleanupFailure;
            }
            throw failure;
        }
        try {
            delete(path, cookie);
        } catch (IOException cleanupFailure) {
            throw new CleanupException(null, cleanupFailure);
        }
        return response;
    }

    private void delete(String path, String cookie) throws IOException, InterruptedException {
        if (http.exchange("DELETE", path, null, cookie).status() != 204) {
            throw new LoopbackHttp.InvalidResponseException("Expected conversation deletion");
        }
    }

    public static final class CleanupException extends IOException {
        CleanupException(Throwable failure, IOException cleanupFailure) {
            super("Conversation cleanup failed", failure);
            addSuppressed(cleanupFailure);
        }
    }
}
