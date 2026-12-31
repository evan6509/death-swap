package com.deathswap.proxy;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

final class JsonFiles {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private JsonFiles() { }

    static <T> T read(Path file, Class<T> type) throws IOException {
        try (var input = Files.newInputStream(file)) {
            byte[] bytes = input.readNBytes(131073);
            if (bytes.length > 131072) throw new IOException("Network file exceeds 128 KiB: " + file);
            var json = com.google.gson.JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            if (type == RoundController.Reset.class) timestamp(json, "requestedAt");
            if (json.has("resetRequestedAt")) timestamp(json, "resetRequestedAt");
            if (json.has("transfer") && json.get("transfer").isJsonObject()) {
                var transfer = json.getAsJsonObject("transfer");
                if (transfer.has("resetRequestedAt")) timestamp(transfer, "resetRequestedAt");
            }
            T value = GSON.fromJson(json, type);
            if (value == null) throw new IOException("Empty JSON object: " + file);
            return value;
        } catch (RuntimeException e) {
            throw new IOException("Invalid JSON: " + file, e);
        }
    }

    private static void timestamp(com.google.gson.JsonObject json, String key) throws IOException {
        var value = json.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                || !value.getAsString().matches("[0-9]{1,19}") || Long.parseLong(value.getAsString()) > System.currentTimeMillis())
            throw new IOException("Invalid " + key);
    }

    static void write(Path file, Object value) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path temporary = Files.createTempFile(file.toAbsolutePath().getParent(), file.getFileName() + ".", ".tmp");
        try {
            Files.writeString(temporary, GSON.toJson(value), StandardCharsets.UTF_8);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                // A shared volume without rename atomicity is not safe for the reset protocol.
                throw new IOException("Atomic rename is required for " + file, e);
            }
            try (FileChannel directory = FileChannel.open(file.toAbsolutePath().getParent(), StandardOpenOption.READ)) {
                directory.force(true);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
