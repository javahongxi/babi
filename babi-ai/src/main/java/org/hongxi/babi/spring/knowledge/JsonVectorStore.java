package org.hongxi.babi.spring.knowledge;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Local-file vector store persisting embedded chunks to {@code {storeDir}/store.json}.
 *
 * <p>Framework-free counterpart of the AgentScope build: chunks are kept in a flat
 * DTO form (id/text/source/vector) and searched by brute-force cosine similarity —
 * fine for a personal knowledge base of a few thousand chunks. Writes go through a
 * temp file + atomic move so a crash never leaves a half-written store.
 */
public class JsonVectorStore {

    private static final Logger log = LoggerFactory.getLogger(JsonVectorStore.class);
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /** One embedded chunk. */
    public record Chunk(String id, String text, String source, float[] vector) {}

    /** A chunk with its similarity to the query vector. */
    public record SearchResult(Chunk chunk, double score) {}

    private final Path storeFile;
    private final int dimensions;
    private final Map<String, Chunk> chunks = new LinkedHashMap<>();

    public JsonVectorStore(Path storeDir, int dimensions) {
        this.storeFile = storeDir.resolve("store.json");
        this.dimensions = dimensions;
        load();
    }

    private synchronized void load() {
        if (!Files.exists(storeFile)) {
            return;
        }
        try {
            Chunk[] arr = MAPPER.readValue(storeFile.toFile(), Chunk[].class);
            for (Chunk c : arr) {
                chunks.put(c.id(), c);
            }
            log.info("Loaded {} knowledge chunks from {}", chunks.size(), storeFile);
        } catch (RuntimeException e) {
            log.warn("Failed to load knowledge store {}: {}", storeFile, e.getMessage());
        }
    }

    public synchronized void add(List<Chunk> newChunks) throws IOException {
        if (newChunks == null || newChunks.isEmpty()) {
            return;
        }
        for (Chunk c : newChunks) {
            validateDimensions(c.vector());
            chunks.put(c.id(), c);
        }
        persist();
    }

    /** Brute-force cosine search, best first, capped at topK. */
    public synchronized List<SearchResult> search(float[] query, int topK, double scoreThreshold) {
        validateDimensions(query);
        List<SearchResult> results = new ArrayList<>();
        for (Chunk c : chunks.values()) {
            double similarity = cosineSimilarity(query, c.vector());
            if (similarity < scoreThreshold) {
                continue;
            }
            results.add(new SearchResult(c, similarity));
        }
        results.sort(Comparator.comparing(SearchResult::score, Comparator.reverseOrder()));
        return results.size() > topK ? new ArrayList<>(results.subList(0, topK)) : results;
    }

    /** Lists ingested sources with their chunk counts (insertion order). */
    public synchronized Map<String, Long> listSources() {
        Map<String, Long> bySource = new LinkedHashMap<>();
        for (Chunk c : chunks.values()) {
            bySource.merge(c.source(), 1L, Long::sum);
        }
        return bySource;
    }

    /** Removes all chunks belonging to a source file; returns the removed count. */
    public synchronized int deleteBySource(String source) throws IOException {
        int before = chunks.size();
        chunks.values().removeIf(c -> c.source().equals(source));
        int removed = before - chunks.size();
        if (removed > 0) {
            persist();
        }
        return removed;
    }

    public synchronized int size() {
        return chunks.size();
    }

    private void validateDimensions(float[] vector) {
        if (vector == null || vector.length != dimensions) {
            throw new IllegalArgumentException(
                    "Embedding dimensions mismatch: expected " + dimensions
                            + ", got " + (vector == null ? "null" : vector.length));
        }
    }

    /** Cosine similarity in [-1, 1]; zero vectors yield 0. */
    private static double cosineSimilarity(float[] a, float[] b) {
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }
        if (normA == 0.0 || normB == 0.0) {
            return 0.0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private void persist() throws IOException {
        Files.createDirectories(storeFile.getParent());
        Path tmp = storeFile.resolveSibling("store.json.tmp");
        MAPPER.writerWithDefaultPrettyPrinter()
                .writeValue(tmp.toFile(), new ArrayList<>(chunks.values()));
        try {
            Files.move(tmp, storeFile,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, storeFile, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
