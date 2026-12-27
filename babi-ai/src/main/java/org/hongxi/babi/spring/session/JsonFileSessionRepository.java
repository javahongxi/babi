package org.hongxi.babi.spring.session;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.support.SessionEventCodec;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.session.EventType;
import org.springframework.util.Assert;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * File-backed {@link SessionRepository} persisting each session under
 * {@code <root>/<sessionId>/} as {@code session.json} (metadata + log version)
 * and an append-only {@code events.jsonl} (one encoded event per line).
 *
 * <p>Event encoding/decoding delegates to {@link SessionEventCodec} so message
 * parts (text, reasoning, tool calls) survive a restart — giving babi the
 * session resume capability the AgentScope build had via its state store.
 *
 * <p>All state is loaded into memory at startup; mutations update memory and
 * flush to disk under a single write lock. Sized for a personal assistant —
 * the log per session stays small thanks to compaction.
 */
public class JsonFileSessionRepository implements SessionRepository {

    private static final String SESSION_FILE = "session.json";
    private static final String EVENTS_FILE = "events.jsonl";

    private final Path root;
    private final SessionEventCodec codec = new SessionEventCodec();
    private final Object writeLock = new Object();
    private final Map<String, SessionData> store = new ConcurrentHashMap<>();

    public JsonFileSessionRepository(Path root) throws IOException {
        this.root = root;
        Files.createDirectories(root);
        loadAll();
    }

    public Path getRoot() {
        return root;
    }

    // -------------------------------------------------------------------------
    // Sessions
    // -------------------------------------------------------------------------

    @Override
    public Session save(Session session) {
        Assert.notNull(session, "session must not be null");
        SessionData saved;
        synchronized (writeLock) {
            saved = store.compute(session.id(), (id, existing) -> {
                if (existing == null) {
                    return new SessionData(session, List.of(), 0L);
                }
                // Keep the original creation time, like the JDBC repository does.
                Session updated = Session.builder()
                        .id(session.id())
                        .createdAt(existing.session().createdAt())
                        .expiresAt(session.expiresAt())
                        .metadata(session.metadata())
                        .build();
                return new SessionData(updated, existing.events(), existing.version());
            });
            writeSessionJson(saved);
        }
        return saved.session();
    }

    @Override
    public boolean saveIfAbsent(Session session) {
        Assert.notNull(session, "session must not be null");
        synchronized (writeLock) {
            boolean inserted = store.putIfAbsent(session.id(), new SessionData(session, List.of(), 0L)) == null;
            if (inserted) {
                writeSessionJson(store.get(session.id()));
            }
            return inserted;
        }
    }

    @Override
    public @Nullable Session findById(String sessionId) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        SessionData data = store.get(sessionId);
        return data != null ? data.session() : null;
    }

    @Override
    public List<Session> findByMetadata(String name, String value) {
        Assert.hasText(name, "name must not be null or empty");
        Assert.notNull(value, "value must not be null");
        return store.values()
                .stream()
                .map(SessionData::session)
                .filter(s -> s.metadata().containsKey(name) && value.equals(String.valueOf(s.metadata().get(name))))
                .sorted(Comparator.comparing(Session::createdAt).thenComparing(Session::id))
                .toList();
    }

    @Override
    public void delete(String sessionId) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        synchronized (writeLock) {
            store.remove(sessionId);
            deleteSessionDir(sessionId);
        }
    }

    @Override
    public int deleteExpiredSessions(Instant before) {
        Assert.notNull(before, "before must not be null");
        int[] deleted = {0};
        synchronized (writeLock) {
            for (String sessionId : store.keySet()) {
                store.computeIfPresent(sessionId, (id, data) -> {
                    Instant expiresAt = data.session().expiresAt();
                    if (expiresAt != null && expiresAt.isBefore(before)) {
                        deleted[0]++;
                        deleteSessionDir(id);
                        return null;
                    }
                    return data;
                });
            }
        }
        return deleted[0];
    }

    // -------------------------------------------------------------------------
    // Events
    // -------------------------------------------------------------------------

    @Override
    public void appendEvent(SessionEvent event) {
        Assert.notNull(event, "event must not be null");
        String sessionId = event.getSessionId();
        synchronized (writeLock) {
            boolean[] appended = {false};
            SessionData saved = store.compute(sessionId, (id, existing) -> {
                if (existing == null) {
                    throw new IllegalArgumentException("Session not found: " + sessionId);
                }
                boolean alreadyAppended = existing.events().stream()
                        .anyMatch(e -> e.getId().equals(event.getId()));
                if (alreadyAppended) {
                    return existing; // idempotent replay
                }
                List<SessionEvent> newEvents = new ArrayList<>(existing.events());
                newEvents.add(event);
                appended[0] = true;
                return existing.withEvents(newEvents);
            });
            if (appended[0]) {
                appendEventLine(sessionId, event);
                writeSessionJson(saved);
            }
        }
    }

    @Override
    public boolean appendEvents(String sessionId, List<SessionEvent> events, long expectedVersion) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        Assert.notEmpty(events, "events must not be empty");
        synchronized (writeLock) {
            boolean[] success = {false};
            SessionData saved = store.compute(sessionId, (id, existing) -> {
                if (existing == null) {
                    throw new IllegalArgumentException("Session not found: " + sessionId);
                }
                if (existing.version() != expectedVersion) {
                    return existing;
                }
                Set<String> ids = new java.util.HashSet<>();
                existing.events().forEach(e -> ids.add(e.getId()));
                for (SessionEvent event : events) {
                    Assert.isTrue(sessionId.equals(event.getSessionId()),
                            () -> "Event '" + event.getId() + "' belongs to session '" + event.getSessionId() + "'");
                    Assert.isTrue(ids.add(event.getId()),
                            () -> "Event id '" + event.getId() + "' is already in the log of session " + sessionId);
                }
                List<SessionEvent> newEvents = new ArrayList<>(existing.events());
                newEvents.addAll(events);
                success[0] = true;
                return existing.withEvents(newEvents);
            });
            if (success[0]) {
                for (SessionEvent event : events) {
                    appendEventLine(sessionId, event);
                }
                writeSessionJson(saved);
            }
            return success[0];
        }
    }

    @Override
    public long getEventVersion(String sessionId) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        SessionData data = store.get(sessionId);
        return data != null ? data.version() : 0L;
    }

    @Override
    public List<SessionEvent> findEvents(String sessionId, EventFilter filter) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        Assert.notNull(filter, "filter must not be null");
        SessionData data = store.get(sessionId);
        return data != null ? filter.apply(data.events()) : List.of();
    }

    // -------------------------------------------------------------------------
    // Persistence
    // -------------------------------------------------------------------------

    private void appendEventLine(String sessionId, SessionEvent event) {
        SessionEventCodec.EncodedEvent encoded = codec.encode(event);
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("id", event.getId());
        line.put("sessionId", sessionId);
        line.put("timestamp", event.getTimestamp().toEpochMilli());
        line.put("type", event.getType().name());
        line.put("messageType", encoded.messageType() != null ? encoded.messageType().name() : null);
        line.put("text", encoded.text());
        line.put("payload", encoded.payload());
        line.put("metadata", event.getMetadata());
        appendLine(sessionDir(sessionId).resolve(EVENTS_FILE), codec.toJson(line));
    }

    @SuppressWarnings("unchecked")
    private @Nullable SessionEvent decodeEventLine(String line) {
        try {
            Map<String, Object> obj = codec.fromJsonMap(line);
            String id = (String) obj.get("id");
            String sessionId = (String) obj.get("sessionId");
            long timestamp = ((Number) obj.get("timestamp")).longValue();
            EventType type = EventType.of((String) obj.get("type"));
            String messageType = (String) obj.get("messageType");
            String text = (String) obj.get("text");
            String payload = (String) obj.get("payload");
            Map<String, Object> metadata = obj.get("metadata") instanceof Map<?, ?> m
                    ? (Map<String, Object>) m : Map.of();
            return codec.decode(new SessionEventCodec.EncodedEvent(
                            type,
                            messageType != null ? MessageType.valueOf(messageType) : null,
                            text,
                            payload != null ? payload : ""))
                    .id(id)
                    .sessionId(sessionId)
                    .timestamp(Instant.ofEpochMilli(timestamp))
                    .metadata(metadata)
                    .build();
        } catch (Exception e) {
            // Damaged line: skip rather than fail the whole session load
            return null;
        }
    }

    private void writeSessionJson(SessionData data) {
        Session session = data.session();
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("id", session.id());
        obj.put("createdAt", session.createdAt().toEpochMilli());
        obj.put("expiresAt", session.expiresAt() != null ? session.expiresAt().toEpochMilli() : null);
        obj.put("metadata", session.metadata());
        obj.put("version", data.version());
        Path file = sessionDir(session.id()).resolve(SESSION_FILE);
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(SESSION_FILE + ".tmp");
            Files.writeString(tmp, codec.toJson(obj),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIoException("Failed to write " + file, e);
        }
    }

    private void appendLine(Path file, String json) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, json + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIoException("Failed to append to " + file, e);
        }
    }

    private Path sessionDir(String sessionId) {
        return root.resolve(sessionId);
    }

    private void deleteSessionDir(String sessionId) {
        Path dir = sessionDir(sessionId);
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path p : paths) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            throw new UncheckedIoException("Failed to delete session dir " + dir, e);
        }
    }

    private void loadAll() throws IOException {
        try (Stream<Path> dirs = Files.list(root)) {
            for (Path dir : dirs.toList()) {
                Path sessionFile = dir.resolve(SESSION_FILE);
                if (!Files.isDirectory(dir) || !Files.exists(sessionFile)) {
                    continue;
                }
                Map<String, Object> obj = codec.fromJsonMap(Files.readString(sessionFile));
                String id = (String) obj.get("id");
                if (id == null) {
                    continue;
                }
                Session.Builder sessionBuilder = Session.builder()
                        .id(id)
                        .createdAt(Instant.ofEpochMilli(((Number) obj.get("createdAt")).longValue()))
                        .metadata(metadataOf(obj));
                Object expiresAt = obj.get("expiresAt");
                if (expiresAt instanceof Number n) {
                    sessionBuilder.expiresAt(Instant.ofEpochMilli(n.longValue()));
                }
                List<SessionEvent> events = new ArrayList<>();
                Path eventsFile = dir.resolve(EVENTS_FILE);
                if (Files.exists(eventsFile)) {
                    for (String line : Files.readAllLines(eventsFile)) {
                        if (line.isBlank()) {
                            continue;
                        }
                        SessionEvent event = decodeEventLine(line);
                        if (event != null) {
                            events.add(event);
                        }
                    }
                }
                long version = obj.get("version") instanceof Number n ? n.longValue() : events.size();
                store.put(id, new SessionData(sessionBuilder.build(), events, version));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> metadataOf(Map<String, Object> obj) {
        return obj.get("metadata") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private record SessionData(Session session, List<SessionEvent> events, long version) {

        SessionData withEvents(List<SessionEvent> newEvents) {
            return new SessionData(this.session, newEvents, this.version + 1);
        }
    }

    /** Runtime wrapper so lock-free reads don't swallow real IO failures silently. */
    public static class UncheckedIoException extends RuntimeException {
        public UncheckedIoException(String message, IOException cause) {
            super(message, cause);
        }
    }
}
