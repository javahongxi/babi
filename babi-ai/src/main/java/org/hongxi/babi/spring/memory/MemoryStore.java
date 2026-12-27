package org.hongxi.babi.spring.memory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * File-backed long-term memory: the Spring AI counterpart of AgentScope Harness's
 * two-layer memory. Spring AI 2.1 has no equivalent — its Session API only persists the
 * event log of a single session, so nothing survives into the next one.
 *
 * <p>Layout, one store shared by every session of this workspace:
 * <pre>
 * {root}/MEMORY.md             curated facts — the only file injected into the prompt
 * {root}/memory/YYYY-MM-DD.md  append-only daily journal of every save
 * </pre>
 *
 * <p>Not namespacing by session is the point: a new chat window still sees the user's
 * preferences and past decisions. The trade-off is that one workspace's memory is global —
 * a shared machine would mix users, and {@code DELETE /api/chat/memory} clears it all.
 *
 * <p>Both layers are written by the model through {@code MemoryTool} only. Nothing here
 * calls a model: the Harness flush/consolidation middleware is deliberately not
 * replicated, so memory costs zero extra LLM calls and the model curates MEMORY.md
 * itself (dedup and {@code replace} supersede stale entries in place).
 *
 * <p>Reads never throw for a store that was never written; writes are serialized under a
 * single lock, which is enough for a personal assistant.
 */
public class MemoryStore {

    private static final Logger log = LoggerFactory.getLogger(MemoryStore.class);

    /** Curated layer, injected into the system prompt. */
    public static final String MEMORY_FILE = "MEMORY.md";
    /** Directory of the append-only journal layer, relative to the store root. */
    public static final String JOURNAL_DIR = "memory";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final String MEMORY_HEADER = """
            # Long-Term Memory

            Durable facts about the user and this project, remembered across sessions.
            Maintained through the memory_save tool (never edited with the file tools).
            """;

    /** Soft cap on curated entries; the oldest bullets are dropped beyond it. */
    static final int MAX_ENTRIES = 200;

    private final Path root;
    private final Object writeLock = new Object();

    public MemoryStore(Path root) throws IOException {
        this.root = root.toAbsolutePath().normalize();
        Files.createDirectories(this.root);
    }

    public Path getRoot() {
        return root;
    }

    // -------------------------------------------------------------------------
    // Paths
    // -------------------------------------------------------------------------

    /** The curated layer of this workspace, the file injected into the system prompt. */
    public Path memoryPath() {
        return root.resolve(MEMORY_FILE);
    }

    /** Directory of the daily journals. */
    public Path journalDir() {
        return root.resolve(JOURNAL_DIR);
    }

    public Path journalPath(LocalDate date) {
        return journalDir().resolve(date.format(DAY) + ".md");
    }

    // -------------------------------------------------------------------------
    // Curated layer
    // -------------------------------------------------------------------------

    /** The curated MEMORY.md content, or an empty string when there is none. */
    public String readMemory() {
        try {
            Path file = memoryPath();
            if (!Files.isRegularFile(file)) {
                return "";
            }
            return Files.readString(file).strip();
        } catch (IOException e) {
            log.warn("Failed to read {}: {}", memoryPath(), e.getMessage());
            return "";
        }
    }

    /**
     * Record a durable fact: append it to today's journal and merge it into MEMORY.md.
     *
     * <p>Without {@code replace} an identical (or contained) entry is skipped, so repeated
     * saves stay idempotent. With {@code replace} the first entry matching that text is
     * overwritten in place — the model's own consolidation, in lieu of a background job.
     *
     * @return a short report of what happened, meant for the model
     */
    public String save(String content, String replace) throws IOException {
        if (content == null || content.isBlank()) {
            return "Error: content cannot be empty.";
        }
        String fact = normalize(content);
        String old = replace == null || replace.isBlank() ? null : normalize(replace);

        synchronized (writeLock) {
            Files.createDirectories(journalDir());

            List<String> lines = new ArrayList<>();
            if (Files.isRegularFile(memoryPath())) {
                lines.addAll(List.of(Files.readString(memoryPath()).split("\\R", -1)));
            } else {
                lines.add(MEMORY_HEADER.strip());
                lines.add("");
            }

            // a trailing blank line (the file's final newline) would push bullets apart
            while (!lines.isEmpty() && lines.get(lines.size() - 1).isBlank()) {
                lines.remove(lines.size() - 1);
            }

            String bullet = "- " + fact + " _(" + LocalDate.now().format(DAY) + ")_";
            String result;
            boolean written;
            if (old != null) {
                int target = indexOfEntry(lines, old);
                if (target >= 0) {
                    String previous = asEntry(lines.get(target));
                    lines.set(target, bullet);
                    result = "Replaced the entry \"" + abbreviate(previous) + "\" in MEMORY.md.";
                } else {
                    addEntry(lines, bullet);
                    result = "No entry matched replace, so it was added as a new one.";
                }
                written = true;
            } else {
                int covered = indexOfCovering(lines, fact);
                int narrower = indexOfNarrower(lines, fact);
                if (covered >= 0) {
                    // nothing changes in either layer: the journal stays a log of what
                    // MEMORY.md actually holds, so memory_search never repeats a hit
                    result = "Already remembered — MEMORY.md states it, nothing was written.";
                    written = false;
                } else if (narrower >= 0) {
                    String previous = asEntry(lines.get(narrower));
                    lines.set(narrower, bullet);
                    result = "Saved to MEMORY.md, replacing the narrower entry \""
                            + abbreviate(previous) + "\".";
                    written = true;
                } else {
                    addEntry(lines, bullet);
                    result = "Saved to MEMORY.md.";
                    written = true;
                }
            }
            if (!written) {
                log.debug("memory_save -> {}", result);
                return result;
            }

            int dropped = trimEntries(lines);
            Files.writeString(memoryPath(), String.join("\n", lines).stripTrailing() + "\n");
            appendJournal(fact);

            if (dropped > 0) {
                result += " MEMORY.md was full, " + dropped + " oldest entr(y/ies) were dropped.";
            }
            log.debug("memory_save -> {}", result);
            return result;
        }
    }

    // -------------------------------------------------------------------------
    // Journal layer
    // -------------------------------------------------------------------------

    private void appendJournal(String fact) throws IOException {
        LocalDate today = LocalDate.now();
        Path file = journalPath(today);
        if (!Files.isRegularFile(file)) {
            Files.writeString(file, "# Memory journal — " + today.format(DAY) + "\n");
        }
        Files.writeString(file,
                "- [" + LocalDateTime.now().format(STAMP) + "] " + fact + "\n",
                java.nio.file.StandardOpenOption.APPEND);
    }

    /** Journal filenames (yyyy-MM-dd.md), newest first. */
    public List<String> listJournals() {
        Path dir = journalDir();
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".md"))
                    .map(p -> p.getFileName().toString())
                    .sorted(Comparator.reverseOrder())
                    .toList();
        } catch (IOException e) {
            log.warn("Failed to list journals in {}: {}", dir, e.getMessage());
            return List.of();
        }
    }

    // -------------------------------------------------------------------------
    // Retrieval
    // -------------------------------------------------------------------------

    /**
     * Keyword search over both layers. A line matches when it contains the whole query or
     * any of its whitespace-separated terms (case-insensitive), which also covers
     * unsegmented Chinese queries through the whole-query case.
     *
     * @return formatted {@code [n] file:line — text} hits, or a not-found hint
     */
    public String search(String query, int limit) throws IOException {
        if (query == null || query.isBlank()) {
            return "Error: query cannot be empty.";
        }
        List<Hit> hits = collectHits(query, limit);
        if (hits.isEmpty()) {
            return "No memory found for '" + query.strip() + "'. Memory files: " + memoryFileNames();
        }
        StringBuilder sb = new StringBuilder();
        sb.append(hits.size()).append(" memory hit(s) for '").append(query.strip()).append("':\n");
        int i = 1;
        for (Hit hit : hits) {
            sb.append("[").append(i++).append("] ").append(hit.location())
                    .append(" (matched ").append(hit.score()).append(")\n")
                    .append("    ").append(hit.text()).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /**
     * Read one memory file. Blank or {@code MEMORY.md} is the curated layer,
     * {@code memory} lists the journals, {@code memory/YYYY-MM-DD.md} reads one.
     */
    public String get(String path) throws IOException {
        String rel = path == null ? "" : path.strip();
        // checked first: "memory" is the journal directory, not the curated file
        if (rel.equalsIgnoreCase(JOURNAL_DIR)) {
            List<String> journals = listJournals();
            return journals.isEmpty()
                    ? "No journal yet. memory_save writes one entry per day under " + JOURNAL_DIR + "/."
                    : "Journals (newest first):\n" + String.join("\n", journals);
        }
        if (rel.isEmpty() || rel.equalsIgnoreCase(MEMORY_FILE)) {
            String memory = readMemory();
            return memory.isEmpty() ? "MEMORY.md is empty — nothing has been remembered yet." : memory;
        }
        Path file = root.resolve(rel).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            return "Error: memory file not found: " + rel
                    + ". Valid paths: " + MEMORY_FILE + ", " + JOURNAL_DIR + "/YYYY-MM-DD.md"
                    + ". Existing: " + memoryFileNames();
        }
        return Files.readString(file).strip();
    }

    /** Delete this workspace's memory (both layers); the store root itself is kept. */
    public int clear() {
        List<Path> targets = new ArrayList<>();
        if (Files.isRegularFile(memoryPath())) {
            targets.add(memoryPath());
        }
        Path journals = journalDir();
        if (Files.isDirectory(journals)) {
            try (Stream<Path> files = Files.list(journals)) {
                files.filter(Files::isRegularFile).forEach(targets::add);
            } catch (IOException e) {
                log.warn("Failed to scan journal dir {}: {}", journals, e.getMessage());
            }
        }
        int removed = 0;
        synchronized (writeLock) {
            for (Path file : targets) {
                try {
                    if (Files.deleteIfExists(file)) {
                        removed++;
                    }
                } catch (IOException e) {
                    log.warn("Failed to delete memory file {}: {}", file, e.getMessage());
                }
            }
            try {
                Files.deleteIfExists(journals);
            } catch (IOException ignored) {
                // non-empty because of a concurrent save — fine
            }
        }
        if (removed > 0) {
            log.info("Cleared memory: {} file(s) under {}", removed, root);
        }
        return removed;
    }

    // -------------------------------------------------------------------------
    // Internals
    // -------------------------------------------------------------------------

    private record Hit(String location, String text, int score) {}

    private List<Hit> collectHits(String query, int limit) throws IOException {
        String q = query.strip().toLowerCase(Locale.ROOT);
        Set<String> terms = new LinkedHashSet<>();
        for (String term : q.split("\\s+")) {
            if (term.length() > 1) {
                terms.add(term);
            }
        }
        List<Path> files = new ArrayList<>();
        if (Files.isRegularFile(memoryPath())) {
            files.add(memoryPath());
        }
        Path journalDirectory = journalDir();
        if (Files.isDirectory(journalDirectory)) {
            try (Stream<Path> files0 = Files.list(journalDirectory)) {
                files0.filter(p -> p.getFileName().toString().endsWith(".md"))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString(), Comparator.reverseOrder()))
                        .forEach(files::add);
            }
        }

        List<Hit> hits = new ArrayList<>();
        for (Path file : files) {
            String name = file.getParent().equals(root) ? MEMORY_FILE : JOURNAL_DIR + "/" + file.getFileName();
            List<String> lines = Files.readAllLines(file);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i).strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int score = score(line.toLowerCase(Locale.ROOT), q, terms);
                if (score > 0) {
                    hits.add(new Hit(name + ":" + (i + 1), line, score));
                }
            }
        }
        return hits.stream()
                .sorted(Comparator.comparingInt(Hit::score).reversed())
                .limit(Math.max(1, limit))
                .toList();
    }

    /** Whole-query match weighs more than a single term match. */
    private static int score(String line, String query, Set<String> terms) {
        int score = 0;
        if (line.contains(query)) {
            score += 3;
        }
        for (String term : terms) {
            if (line.contains(term)) {
                score++;
            }
        }
        return score;
    }

    private List<String> memoryFileNames() {
        List<String> names = new ArrayList<>();
        if (Files.isRegularFile(memoryPath())) {
            names.add(MEMORY_FILE);
        }
        for (String journal : listJournals()) {
            names.add(JOURNAL_DIR + "/" + journal);
        }
        return names.isEmpty() ? List.of("none") : names;
    }

    /** Index of the entry line matching {@code text} (equal or contained), -1 when none. */
    private static int indexOfEntry(List<String> lines, String text) {
        String needle = text.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lines.size(); i++) {
            String entry = asEntry(lines.get(i));
            if (entry == null) {
                continue;
            }
            String low = entry.toLowerCase(Locale.ROOT);
            if (low.equals(needle) || low.contains(needle) || needle.contains(low)) {
                return i;
            }
        }
        return -1;
    }

    /** Appends a bullet, keeping a blank line between the header block and the entries. */
    private static void addEntry(List<String> lines, String bullet) {
        if (!lines.isEmpty() && !lines.get(lines.size() - 1).isBlank()
                && asEntry(lines.get(lines.size() - 1)) == null) {
            lines.add("");
        }
        lines.add(bullet);
    }

    /** Entry that already states {@code text} — same wording, or a broader statement. */
    private static int indexOfCovering(List<String> lines, String text) {
        String needle = text.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lines.size(); i++) {
            String entry = asEntry(lines.get(i));
            if (entry == null) {
                continue;
            }
            String low = entry.toLowerCase(Locale.ROOT);
            if (low.equals(needle) || low.contains(needle)) {
                return i;
            }
        }
        return -1;
    }

    /** Entry that is a narrower version of {@code text}: replace it instead of duplicating. */
    private static int indexOfNarrower(List<String> lines, String text) {
        String needle = text.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lines.size(); i++) {
            String entry = asEntry(lines.get(i));
            if (entry == null) {
                continue;
            }
            String low = entry.toLowerCase(Locale.ROOT);
            if (low.length() >= 8 && needle.contains(low)) {
                return i;
            }
        }
        return -1;
    }

    private static String abbreviate(String entry) {
        if (entry == null) {
            return "";
        }
        return entry.length() > 60 ? entry.substring(0, 60) + "…" : entry;
    }

    /** The text of a bullet line, or null when the line is not an entry. */
    private static String asEntry(String line) {
        if (line == null) {
            return null;
        }
        String trimmed = line.strip();
        if (!trimmed.startsWith("- ")) {
            return null;
        }
        String body = trimmed.substring(2).strip();
        // strip the trailing "_(date)_" save stamp before comparing
        int stamp = body.lastIndexOf("_(");
        if (stamp > 0 && body.endsWith(")_")) {
            body = body.substring(0, stamp).strip();
        }
        return body.isEmpty() ? null : body;
    }

    /** Keep at most {@link #MAX_ENTRIES} bullets, dropping the oldest. Returns dropped count. */
    private static int trimEntries(List<String> lines) {
        List<Integer> entries = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (asEntry(lines.get(i)) != null) {
                entries.add(i);
            }
        }
        int dropped = 0;
        while (entries.size() - dropped > MAX_ENTRIES) {
            lines.set(entries.get(dropped), "(dropped)");
            dropped++;
        }
        if (dropped > 0) {
            lines.removeIf("(dropped)"::equals);
        }
        return dropped;
    }

    /** Single line, markdown bullets kept readable, empty input rejected. */
    private static String normalize(String text) {
        String flat = text.strip().replaceAll("\\s+", " ");
        return flat.length() > 600 ? flat.substring(0, 600) + "… (truncated)" : flat;
    }
}
