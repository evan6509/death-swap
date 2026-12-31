package com.deathswap.proxy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class RoundControllerTest {
    @TempDir Path temporary;
    private long now = 100_000;
    private final FakeConnections connections = new FakeConnections();
    private NetworkConfig config;
    private RoundController controller;
    private Path stateFile;
    private String generationA;
    private String generationB;
    private String initialRound;
    private String initialCommand;
    private UUID one;
    private UUID two;

    @BeforeEach
    void setup() throws Exception {
        generationA = UUID.randomUUID().toString();
        generationB = UUID.randomUUID().toString();
        config = new NetworkConfig();
        config.backendServers = new LinkedHashMap<>();
        config.backendServers.put("a", new NetworkConfig.Backend("a", temporary.resolve("a/status.json")));
        config.backendServers.put("b", new NetworkConfig.Backend("b", temporary.resolve("b/status.json")));
        stateFile = temporary.resolve("proxy/state.json");
        writeStatus("a", "ready", null, null, List.of());
        writeStatus("b", "ready", null, null, List.of());
        controller = new RoundController(config, stateFile, connections, () -> now);
        controller.tick();
        RoundController.Control initial = control("a");
        initialRound = initial.roundId();
        initialCommand = initial.commandId();
        writeStatus("a", "waiting", initialRound, initialCommand, List.of());
        controller.tick();
        one = UUID.randomUUID();
        two = UUID.randomUUID();
        connections.locations.put(one, "a");
        connections.locations.put(two, "a");
    }

    @Test
    void requiresExactPrepareAcknowledgmentAndMovesObservers() throws Exception {
        UUID observer = UUID.randomUUID();
        connections.locations.put(observer, "a");
        endRound();
        controller.tick();
        assertEquals(Set.of(one.toString(), two.toString(), observer.toString()), new HashSet<>(control("b").participants()));
        assertTrue(connections.attempts.isEmpty());
        assertTrue(controller.route().isEmpty());

        RoundController.Control command = control("b");
        writeStatus("b", "prepared", command.roundId(), UUID.randomUUID().toString(), command.participants());
        controller.tick();
        assertTrue(connections.attempts.isEmpty());

        acknowledgeDestination();
        controller.tick();
        assertEquals(Set.of(one, two, observer), connections.attempts.keySet());
        assertEquals("b", controller.route().orElseThrow());
        assertFalse(Files.exists(config.resetFile("a")));
    }

    @Test
    void failedPartialTransferRetriesAndNeverResetsOccupiedSource() throws Exception {
        prepareAndConnect();
        connections.finish(one, true);
        connections.finish(two, false);
        writeStatus("a", "ended", initialRound, initialCommand, List.of(one.toString(), two.toString()));
        controller.tick();
        assertEquals(2, connections.attemptCount.get(two));
        assertFalse(Files.exists(config.resetFile("a")));
        assertEquals("a", connections.locations.get(two));

        connections.finish(two, true);
        // The older heartbeat still reports a player even though Velocity already moved them.
        controller.tick();
        assertFalse(Files.exists(config.resetFile("a")));
        writeStatus("a", "ended", initialRound, initialCommand, List.of(one.toString(), two.toString()));
        controller.tick();
        assertTrue(Files.exists(config.resetFile("a")));
        RoundController.Reset reset = JsonFiles.read(config.resetFile("a"), RoundController.Reset.class);
        assertEquals(generationA, reset.generationId());
        assertEquals("a", reset.serverId());
        assertEquals("resetting", persisted().transfer.phase);
    }

    @Test
    void transactionSurvivesRestartWithoutDuplicateReservationOrEarlyReset() throws Exception {
        prepareAndConnect();
        RoundController.Control reserved = control("b");
        connections.finish(one, true);
        connections.finish(two, false);
        controller = new RoundController(config, stateFile, connections, () -> now);
        controller.tick();
        assertEquals(reserved.roundId(), control("b").roundId());
        assertEquals(generationB, persisted().transfer.destinationGeneration);
        assertFalse(Files.exists(config.resetFile("a")));
        connections.finish(two, true);
        writeStatus("a", "ended", initialRound, initialCommand, List.of(one.toString(), two.toString()));
        controller.tick();
        RoundController.Reset reset = JsonFiles.read(config.resetFile("a"), RoundController.Reset.class);
        controller = new RoundController(config, stateFile, connections, () -> now);
        controller.tick();
        assertEquals(reset.requestId(), JsonFiles.read(config.resetFile("a"), RoundController.Reset.class).requestId());
        BackendStatus source = readStatus("a");
        source.state = "resetting";
        source.resetRequestId = reset.requestId();
        source.resetRequestedAt = reset.requestedAt();
        JsonFiles.write(config.statusFile("a"), source);
        controller.tick();
        assertNull(persisted().transfer);
        assertEquals("b", persisted().activeServer);
        assertTrue(persisted().usedGenerations.contains(generationA));
        String consumed = generationA;
        generationA = UUID.randomUUID().toString();
        writeStatus("a", "ready", null, null, List.of());
        controller.tick();
        assertNull(persisted().transfer);
        assertFalse(persisted().usedGenerations.contains(consumed));
        assertTrue(persisted().retiredGenerations.isEmpty());
    }

    @Test
    void resetRetriesPreserveAuthorizedRequestAcrossClockChangesAndRestart() throws Exception {
        prepareAndConnect();
        connections.finish(one, true);
        connections.finish(two, true);
        endRound();
        controller.tick();
        RoundController.Reset authorized = JsonFiles.read(config.resetFile("a"), RoundController.Reset.class);

        // The supervisor can authorize this request while the proxy still sees an ended heartbeat.
        now += 1_000;
        controller.tick();
        assertEquals(authorized, JsonFiles.read(config.resetFile("a"), RoundController.Reset.class),
            "A retry must still match the supervisor's durable authorization receipt");

        controller = new RoundController(config, stateFile, connections, () -> now);
        now += 1_000;
        controller.tick();
        assertEquals(authorized, JsonFiles.read(config.resetFile("a"), RoundController.Reset.class),
            "Proxy restart must replay the same authorized reset payload");
        BackendStatus source = readStatus("a");
        source.state = "resetting";
        source.updatedAt = now;
        source.resetRequestId = authorized.requestId();
        source.resetRequestedAt = authorized.requestedAt();
        JsonFiles.write(config.statusFile("a"), source);
        controller.tick();
        assertNull(persisted().transfer);
        assertEquals("b", persisted().activeServer);
    }

    @Test
    void legacyResetTransactionPreservesPendingRequestTimestamp() throws Exception {
        prepareAndConnect();
        connections.finish(one, true);
        connections.finish(two, true);
        endRound();
        controller.tick();
        RoundController.Reset authorized = JsonFiles.read(config.resetFile("a"), RoundController.Reset.class);
        var legacy = com.google.gson.JsonParser.parseString(Files.readString(stateFile)).getAsJsonObject();
        legacy.getAsJsonObject("transfer").remove("resetRequestedAt");
        JsonFiles.write(stateFile, legacy);

        now += 1_000;
        controller = new RoundController(config, stateFile, connections, () -> now);
        controller.tick();
        assertEquals(authorized, JsonFiles.read(config.resetFile("a"), RoundController.Reset.class),
            "Upgrading an in-flight transaction must retain its existing reset timestamp");
    }

    @Test
    void resetTimestampSurvivesRestartBeforeRequestFileIsWritten() throws Exception {
        prepareAndConnect();
        connections.finish(one, true);
        connections.finish(two, true);
        endRound();
        controller.tick();
        RoundController.Reset original = JsonFiles.read(config.resetFile("a"), RoundController.Reset.class);
        // Simulate a crash after persisting the transaction but before publishing the request.
        Files.delete(config.resetFile("a"));

        now += 1_000;
        controller = new RoundController(config, stateFile, connections, () -> now);
        controller.tick();
        assertEquals(original, JsonFiles.read(config.resetFile("a"), RoundController.Reset.class));
    }

    @Test
    void disconnectedPlayersArePrunedBeforeDestinationStarts() throws Exception {
        endRound();
        controller.tick();
        acknowledgeDestination();
        String originalCommand = control("b").commandId();
        connections.locations.remove(two);
        writeStatus("a", "ended", initialRound, initialCommand, List.of(one.toString(), two.toString()));
        controller.tick();
        assertEquals(List.of(one.toString()), control("b").participants());
        assertNotEquals(originalCommand, control("b").commandId());
        assertTrue(connections.attempts.isEmpty());
        acknowledgeDestination();
        controller.tick();
        assertEquals(Set.of(one), connections.attempts.keySet());
    }

    @ParameterizedTest
    @ValueSource(strings = {"running", "waiting", "ended"})
    void startedDestinationReconcilesLateRosterUpdateAfterProxyRestart(String destinationState) throws Exception {
        boolean lobby = "waiting".equals(destinationState);
        if (lobby) connections.locations.remove(two);
        prepareAndConnect();
        connections.finish(one, true);
        if (!lobby) connections.finish(two, true);
        endRound();
        RoundController.Control original = control("b");
        connections.beforeOnlinePlayers = () -> {
            connections.locations.remove(lobby ? one : two);
            try {
                writeStatus("b", destinationState, original.roundId(), original.commandId(), original.participants());
            } catch (Exception e) { throw new RuntimeException(e); }
        };
        // The destination starts after refreshStatuses reads prepared, before onlineRoster reads the disconnect.
        controller.tick();
        RoundController.Control replacement = control("b");
        assertNotEquals(original.commandId(), replacement.commandId());
        assertEquals(lobby ? List.of() : List.of(one.toString()), replacement.participants());
        assertFalse(Files.exists(config.resetFile("a")));

        controller = new RoundController(config, stateFile, connections, () -> now);
        controller.tick();
        assertEquals("b", controller.route().orElseThrow(),
            "A destination that finalized the same round must remain routable under its original command");
        assertEquals("resetting", persisted().transfer.phase);
        assertEquals(original.commandId(), persisted().transfer.commandId);
        assertEquals(original.participants(), persisted().transfer.participants);
        RoundController.Reset reset = JsonFiles.read(config.resetFile("a"), RoundController.Reset.class);
        BackendStatus source = readStatus("a");
        source.state = "resetting";
        source.resetRequestId = reset.requestId();
        source.resetRequestedAt = reset.requestedAt();
        JsonFiles.write(config.statusFile("a"), source);
        controller.tick();
        assertNull(persisted().transfer);
        assertEquals("b", controller.route().orElseThrow());
        assertEquals(original.participants(), readStatus("b").participants);
    }

    @Test
    void staleFutureUsedOrWrongGenerationBackendCannotBecomeDestination() throws Exception {
        endRound();
        BackendStatus destination = readStatus("b");
        destination.updatedAt = now - 5_001;
        JsonFiles.write(config.statusFile("b"), destination);
        controller.tick();
        assertNull(persisted().transfer.destination);
        destination.updatedAt = now + 1;
        JsonFiles.write(config.statusFile("b"), destination);
        controller.tick();
        assertNull(persisted().transfer.destination);
        destination.updatedAt = now;
        destination.serverId = "wrong";
        JsonFiles.write(config.statusFile("b"), destination);
        controller.tick();
        assertNull(persisted().transfer.destination);
        destination.serverId = "b";
        JsonFiles.write(config.statusFile("b"), destination);
        RoundController.State persisted = persisted();
        persisted.usedGenerations.add(generationB);
        JsonFiles.write(stateFile, persisted);
        controller = new RoundController(config, stateFile, connections, () -> now);
        controller.tick();
        assertNull(persisted().transfer.destination);
        assertFalse(Files.exists(config.controlFile("b")));
    }

    @Test
    void occupiedDestinationIsNeverReservedEvenWhenHeartbeatClaimsEmpty() throws Exception {
        connections.locations.put(UUID.randomUUID(), "b");
        endRound();
        controller.tick();
        assertNull(persisted().transfer.destination);
        assertFalse(Files.exists(config.controlFile("b")));
    }

    @Test
    void reconnectRoutingRejectsStaleGenerationAndResettingBackends() throws Exception {
        assertEquals("a", controller.route().orElseThrow());
        BackendStatus active = readStatus("a");
        active.updatedAt = now - 6_000;
        JsonFiles.write(config.statusFile("a"), active);
        controller.tick();
        assertTrue(controller.route().isEmpty());
        active.updatedAt = now;
        active.generationId = UUID.randomUUID().toString();
        JsonFiles.write(config.statusFile("a"), active);
        controller.tick();
        assertTrue(controller.route().isEmpty());
        active.generationId = generationA;
        active.state = "resetting";
        JsonFiles.write(config.statusFile("a"), active);
        controller.tick();
        assertTrue(controller.route().isEmpty());
    }

    @Test
    void corruptedDurableStateFailsClosed() throws Exception {
        Files.writeString(stateFile, "{broken");
        assertThrows(java.io.IOException.class,
            () -> new RoundController(config, stateFile, connections, () -> now));
    }

    @Test
    void missingStateNeverSplitsAnOccupiedDeploymentIntoAnotherWorld() throws Exception {
        Files.delete(stateFile);
        // Even a heartbeat written just before a join cannot hide actual proxy connections.
        BackendStatus source = readStatus("a");
        source.state = "ready";
        source.onlinePlayers = List.of();
        source.playerCount = 0;
        JsonFiles.write(config.statusFile("a"), source);
        controller = new RoundController(config, stateFile, connections, () -> now);
        controller.tick();
        assertFalse(Files.exists(stateFile));
        assertFalse(Files.exists(config.controlFile("b")));
        assertTrue(controller.route().isEmpty());
    }

    @Test
    void generationChangeAfterAcknowledgedResetCompletesRecoveredTransaction() throws Exception {
        prepareAndConnect();
        connections.finish(one, true);
        connections.finish(two, true);
        writeStatus("a", "ended", initialRound, initialCommand, List.of(one.toString(), two.toString()));
        controller.tick();
        String consumed = generationA;
        generationA = UUID.randomUUID().toString();
        writeStatus("a", "ready", null, null, List.of());
        controller = new RoundController(config, stateFile, connections, () -> now);
        controller.tick();
        assertNull(persisted().transfer);
        assertEquals("b", persisted().activeServer);
        assertFalse(persisted().usedGenerations.contains(consumed));
    }

    @Test void refreshedIdleLobbyAndStandbyStillRotateAfterSeventySeconds() throws Exception {
        connections.locations.clear();
        for (int i = 0; i < 70; i++) {
            now += 1000;
            writeStatus("a", "waiting", initialRound, initialCommand, List.of());
            writeStatus("b", "ready", null, null, List.of());
            controller.tick();
        }
        assertEquals("a", controller.route(one).orElseThrow());
        connections.locations.put(one, "a");
        connections.locations.put(two, "a");
        prepareAndConnect();
        connections.finish(one, true);
        connections.finish(two, true);
        endRound();
        var control = control("b");
        writeStatus("b", "running", control.roundId(), control.commandId(), control.participants());
        controller.tick();
        generationA = UUID.randomUUID().toString();
        writeStatus("a", "ready", null, null, List.of());
        controller.tick();
        assertNull(persisted().transfer);
        assertEquals("b", controller.route(one).orElseThrow());
    }

    @Test void partialMoveReservesSlotsAndRouteExpiresWithoutAnotherPoll() throws Exception {
        prepareAndConnect();
        connections.finish(one, true);
        connections.finish(two, false);
        controller.tick();
        assertTrue(controller.route(UUID.randomUUID()).isEmpty());
        assertEquals("b", controller.route(two).orElseThrow());
        assertFalse(Files.exists(config.resetFile("a")));
        now += 5001;
        assertTrue(controller.route(two).isEmpty());
    }

    @Test void lostStateWaitsForOfflineFormerActive() throws Exception {
        connections.locations.clear();
        Files.delete(stateFile);
        Files.delete(config.statusFile("a"));
        controller = new RoundController(config, stateFile, connections, () -> now);
        controller.tick();
        assertFalse(Files.exists(stateFile));
        writeStatus("a", "waiting", initialRound, initialCommand, List.of());
        controller.tick();
        assertFalse(Files.exists(stateFile));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void departureDuringCountdownSurvivesPromotionAndRestart(boolean beforeAck) throws Exception {
        prepareAndConnect();
        connections.finish(one, true);
        connections.finish(two, true);
        endRound();
        controller.tick();
        var reset = JsonFiles.read(config.resetFile("a"), RoundController.Reset.class);
        if (beforeAck) connections.locations.remove(two);
        var source = readStatus("a");
        source.state = "resetting";
        source.resetRequestId = reset.requestId();
        source.resetRequestedAt = reset.requestedAt();
        JsonFiles.write(config.statusFile("a"), source);
        controller.tick();
        assertNull(persisted().transfer);
        connections.locations.remove(two);
        controller = new RoundController(config, stateFile, connections, () -> now);
        controller.tick();
        assertEquals(List.of(one.toString()), control("b").participants());
        acknowledgeDestination();
        controller.tick();
        var command = control("b");
        writeStatus("b", "waiting", command.roundId(), command.commandId(), command.participants());
        controller.tick();
        assertEquals("b", controller.route(UUID.randomUUID()).orElseThrow());
    }

    @Test void stalledPollCannotBlockRoutingOrExtendFreshness() throws Exception {
        endRound();
        var entered = new CompletableFuture<Void>();
        var resume = new CompletableFuture<Void>();
        connections.beforePlayersOn = () -> {
            entered.complete(null);
            resume.orTimeout(10, java.util.concurrent.TimeUnit.SECONDS).join();
        };
        var blocked = CompletableFuture.runAsync(() -> {
            try { controller.tick(); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
        try {
            entered.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("a", CompletableFuture.supplyAsync(() -> controller.route(one).orElseThrow())
                    .get(2, java.util.concurrent.TimeUnit.SECONDS));
            now += 5001;
            assertTrue(controller.route(one).isEmpty());
        } finally { resume.complete(null); }
        blocked.get(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test void mismatchedResetTimestampCannotRetireSource() throws Exception {
        prepareAndConnect();
        connections.finish(one, true);
        connections.finish(two, true);
        endRound();
        controller.tick();
        var reset = JsonFiles.read(config.resetFile("a"), RoundController.Reset.class);
        var status = readStatus("a");
        status.state = "resetting";
        status.resetRequestId = reset.requestId();
        status.resetRequestedAt = reset.requestedAt() - 1;
        JsonFiles.write(config.statusFile("a"), status);
        assertThrows(java.io.IOException.class, controller::tick);
        assertNotNull(persisted().transfer);
    }

    @Test void fileLimitsAndTimestampTypes() throws Exception {
        var status = readStatus("a");
        status.onlinePlayers = java.util.stream.IntStream.range(0, 1024).mapToObj(i -> UUID.randomUUID().toString()).toList();
        status.participants = status.onlinePlayers;
        status.playerCount = 1024;
        JsonFiles.write(config.statusFile("a"), status);
        assertTrue(readStatus("a").valid("a", now, 5));
        Files.writeString(config.statusFile("a"), " ".repeat(131073));
        assertThrows(java.io.IOException.class, () -> readStatus("a"));
        for (String value : List.of("null", "-1", "1.5", "1.0", "9223372036854775808")) {
            Files.writeString(config.statusFile("a"), "{\"requestedAt\":" + value + "}");
            assertThrows(java.io.IOException.class, () -> JsonFiles.read(config.statusFile("a"), RoundController.Reset.class));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void countdownPrunesAfterTransferAcrossResetAndRestart(boolean alreadyReset) throws Exception {
        UUID three = UUID.randomUUID();
        connections.locations.put(three, "a");
        prepareAndConnect();
        for (var player : List.of(one, two, three)) connections.finish(player, true);
        endRound();
        controller.tick();
        RoundController.Reset reset = JsonFiles.read(config.resetFile("a"), RoundController.Reset.class);
        var original = control("b");
        if (alreadyReset) acknowledgeReset(reset);
        connections.locations.remove(three);
        controller = new RoundController(config, stateFile, connections, () -> now);
        controller.tick();
        var update = control("b");
        assertNotEquals(original.commandId(), update.commandId());
        assertEquals(original.roundId(), update.roundId());
        assertEquals(Set.of(one.toString(), two.toString()), Set.copyOf(update.participants()));
        assertEquals("b", controller.route().orElseThrow());
        Files.delete(config.controlFile("b"));
        controller = new RoundController(config, stateFile, connections, () -> now);
        controller.tick();
        assertEquals(update, control("b"));
        if (!alreadyReset) acknowledgeReset(reset);
        assertEquals(reset, JsonFiles.read(config.resetFile("a"), RoundController.Reset.class));
        acknowledgeDestination();
        controller.tick();
        assertNull(persisted().pendingRoster);
        assertEquals(update.commandId(), persisted().activeCommandId);
        writeStatus("b", "running", update.roundId(), update.commandId(), update.participants());
        connections.locations.remove(one);
        controller.tick();
        assertEquals(update, control("b"));
        assertEquals("b", controller.route().orElseThrow());
    }

    @Test
    void countdownFinalizedUnderPreviousCommandWinsRace() throws Exception {
        prepareAndConnect();
        connections.finish(one, true);
        connections.finish(two, true);
        endRound();
        controller.tick();
        var original = control("b");
        connections.locations.remove(two);
        controller.tick();
        assertNotNull(persisted().pendingRoster);
        writeStatus("b", "running", original.roundId(), original.commandId(), original.participants());
        controller = new RoundController(config, stateFile, connections, () -> now);
        acknowledgeReset(JsonFiles.read(config.resetFile("a"), RoundController.Reset.class));
        assertNull(persisted().pendingRoster);
        assertEquals(original.commandId(), persisted().activeCommandId);
        assertEquals("b", controller.route().orElseThrow());
    }

    private void acknowledgeReset(RoundController.Reset reset) throws Exception {
        BackendStatus source = readStatus("a");
        source.state = "resetting";
        source.resetRequestId = reset.requestId();
        source.resetRequestedAt = reset.requestedAt();
        JsonFiles.write(config.statusFile("a"), source);
        controller.tick();
        assertNull(persisted().transfer);
    }

    private void prepareAndConnect() throws Exception {
        endRound();
        controller.tick();
        acknowledgeDestination();
        controller.tick();
    }

    private void endRound() throws Exception {
        writeStatus("a", "ended", initialRound, initialCommand, List.of(one.toString(), two.toString()));
    }

    private void acknowledgeDestination() throws Exception {
        RoundController.Control command = control("b");
        writeStatus("b", "prepared", command.roundId(), command.commandId(), command.participants());
    }

    private RoundController.Control control(String backend) throws Exception {
        return JsonFiles.read(config.controlFile(backend), RoundController.Control.class);
    }

    private RoundController.State persisted() throws Exception { return JsonFiles.read(stateFile, RoundController.State.class); }
    private BackendStatus readStatus(String backend) throws Exception { return JsonFiles.read(config.statusFile(backend), BackendStatus.class); }

    private void writeStatus(String backend, String state, String round, String command, List<String> participants) throws Exception {
        BackendStatus status = new BackendStatus();
        status.schemaVersion = 1;
        status.serverId = backend;
        status.generationId = "a".equals(backend) ? generationA : generationB;
        status.bootId = UUID.randomUUID().toString();
        status.updatedAt = now;
        status.state = state;
        status.onlinePlayers = connections.playersOn(backend).stream().map(UUID::toString).toList();
        status.playerCount = status.onlinePlayers.size();
        status.roundId = round;
        status.commandId = command;
        status.participants = participants;
        status.endedRoundId = "ended".equals(state) ? round : null;
        JsonFiles.write(config.statusFile(backend), status);
    }

    private static final class FakeConnections implements RoundController.Connections {
        final Map<UUID, String> locations = new HashMap<>();
        final Map<UUID, CompletableFuture<Boolean>> attempts = new HashMap<>();
        final Map<UUID, Integer> attemptCount = new HashMap<>();
        final Map<UUID, String> targets = new HashMap<>();
        Runnable beforeOnlinePlayers;
        Runnable beforePlayersOn;

        @Override public boolean registered(String backend) { return Set.of("a", "b").contains(backend); }
        @Override public Set<UUID> playersOn(String backend) {
            Runnable action = beforePlayersOn;
            beforePlayersOn = null;
            if (action != null) action.run();
            Set<UUID> players = new HashSet<>();
            locations.forEach((uuid, server) -> { if (backend.equals(server)) players.add(uuid); });
            return players;
        }
        @Override public Set<UUID> onlinePlayers() {
            Runnable action = beforeOnlinePlayers;
            beforeOnlinePlayers = null;
            if (action != null) action.run();
            return Set.copyOf(locations.keySet());
        }
        @Override public String currentServer(UUID player) { return locations.get(player); }
        @Override public CompletableFuture<Boolean> connect(UUID player, String backend) {
            CompletableFuture<Boolean> result = new CompletableFuture<>();
            attempts.put(player, result);
            targets.put(player, backend);
            attemptCount.merge(player, 1, Integer::sum);
            return result;
        }
        void finish(UUID player, boolean successful) {
            if (successful) locations.put(player, targets.get(player));
            attempts.get(player).complete(successful);
        }
    }
}
