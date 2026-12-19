package org.hongxi.babi.spring.tool;

import org.hongxi.babi.spring.knowledge.JsonVectorStore;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.reader.TextReader;
import org.springframework.ai.reader.markdown.MarkdownDocumentReader;
import org.springframework.ai.reader.markdown.config.MarkdownDocumentReaderConfig;
import org.springframework.ai.reader.pdf.PagePdfDocumentReader;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.core.io.FileSystemResource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Conversation-driven local knowledge base tools.
 *
 * <p>Spring AI counterpart of the AgentScope build: documents are parsed with the
 * spring-ai document readers, chunked, embedded via the configured
 * {@link EmbeddingModel} (DashScope through the OpenAI-compatible endpoint), and
 * persisted locally by {@link JsonVectorStore}. Retrieval is semantic search over
 * ingested chunks — for files not yet ingested use glob/read tools instead.
 */
public class KnowledgeTool {

    /** Chunk size for flat text formats (characters). */
    private static final int CHUNK_SIZE = 800;
    /** Overlap between consecutive text chunks (characters). */
    private static final int CHUNK_OVERLAP = 100;

    private final EmbeddingModel embeddingModel;
    private final JsonVectorStore store;
    private final int topK;

    public KnowledgeTool(EmbeddingModel embeddingModel, JsonVectorStore store, int topK) {
        this.embeddingModel = embeddingModel;
        this.store = store;
        this.topK = topK;
    }

    @Tool(name = "knowledge_add",
            description = "Ingest a document into the local knowledge base for later semantic search. "
                    + "Supported formats: pdf, docx, txt, md, rst. The file is chunked, embedded, "
                    + "and persisted locally. Re-adding the same file refreshes its chunks.")
    public String knowledgeAdd(
            @ToolParam(description = "Path to the document (absolute or ~ supported)") String path) {
        if (path == null || path.isBlank()) {
            return "Error: path cannot be empty";
        }
        Path file = expand(path);
        if (!Files.isRegularFile(file)) {
            return "Error: file not found: " + file;
        }
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        try {
            List<String> texts = readTexts(name, file);
            if (texts == null) {
                return "Error: unsupported format '" + name
                        + "'. Supported: pdf, docx, txt, md, rst (legacy .doc must be converted to .docx first)";
            }
            texts = texts.stream().map(String::strip).filter(t -> !t.isEmpty()).toList();
            if (texts.isEmpty()) {
                return "No extractable text found in: " + file;
            }
            String source = file.toString();
            // Readers generate fresh ids per read, so drop the previous chunks of this
            // source first to make re-adding a true refresh.
            store.deleteBySource(source);
            List<JsonVectorStore.Chunk> chunks = new ArrayList<>(texts.size());
            for (String text : texts) {
                float[] vector = embeddingModel.embed(text);
                chunks.add(new JsonVectorStore.Chunk(UUID.randomUUID().toString(), text, source, vector));
            }
            store.add(chunks);
            return "Added " + chunks.size() + " chunks from " + source
                    + " to the knowledge base (" + store.size() + " chunks total).";
        } catch (Exception e) {
            return "Error ingesting " + file + ": " + e.getMessage();
        }
    }

    @Tool(name = "knowledge_search",
            description = "Semantic search over the local knowledge base (previously ingested documents). "
                    + "Returns the most relevant text chunks with their source files and similarity scores. "
                    + "Use knowledge_list to see what is ingested; use glob/read for files not in the knowledge base.")
    public String knowledgeSearch(
            @ToolParam(description = "Natural-language query describing what to find") String query) {
        if (query == null || query.isBlank()) {
            return "Error: query cannot be empty";
        }
        if (store.size() == 0) {
            return "Knowledge base is empty. Use knowledge_add to ingest documents first.";
        }
        try {
            float[] vector = embeddingModel.embed(query);
            List<JsonVectorStore.SearchResult> results = store.search(vector, topK, 0.0);
            if (results.isEmpty()) {
                return "No relevant chunks found for: " + query;
            }
            StringBuilder sb = new StringBuilder();
            int i = 1;
            for (JsonVectorStore.SearchResult r : results) {
                sb.append("[").append(i++).append("] ")
                        .append(r.chunk().source())
                        .append(String.format(" (score %.3f)%n", r.score()))
                        .append(r.chunk().text().strip())
                        .append("\n\n");
            }
            return sb.toString().strip();
        } catch (Exception e) {
            return "Error searching knowledge base: " + e.getMessage();
        }
    }

    @Tool(name = "knowledge_list",
            description = "List all documents currently ingested in the local knowledge base, "
                    + "with their source paths and chunk counts.")
    public String knowledgeList() {
        Map<String, Long> sources = store.listSources();
        if (sources.isEmpty()) {
            return "Knowledge base is empty. Use knowledge_add to ingest documents.";
        }
        StringBuilder sb = new StringBuilder();
        sources.forEach((source, count) ->
                sb.append("- ").append(source).append(" (").append(count).append(" chunks)\n"));
        return sb.toString().strip();
    }

    @Tool(name = "knowledge_remove",
            description = "Remove a document (all its chunks) from the local knowledge base by its source path. "
                    + "Use knowledge_list to get the exact source paths.")
    public String knowledgeRemove(
            @ToolParam(description = "Source file path as shown by knowledge_list") String source) {
        if (source == null || source.isBlank()) {
            return "Error: source cannot be empty";
        }
        try {
            int removed = store.deleteBySource(source);
            if (removed == 0) {
                return "No chunks found for source: " + source + ". Use knowledge_list to see exact paths.";
            }
            return "Removed " + removed + " chunks of " + source
                    + " (" + store.size() + " chunks remaining).";
        } catch (Exception e) {
            return "Error removing " + source + ": " + e.getMessage();
        }
    }

    /**
     * Parse the file into chunk texts using the reader matching its extension;
     * null means unsupported. Pdf splits per page, markdown per section, docx via
     * Tika; flat text is chunked with a sliding window.
     */
    private static List<String> readTexts(String lowerName, Path file) {
        var resource = new FileSystemResource(file);
        if (lowerName.endsWith(".pdf")) {
            return new PagePdfDocumentReader(resource).get().stream().map(Document::getText).toList();
        }
        if (lowerName.endsWith(".docx") || lowerName.endsWith(".doc")) {
            return new TikaDocumentReader(resource).get().stream().map(Document::getText).toList();
        }
        if (lowerName.endsWith(".md")) {
            return new MarkdownDocumentReader(resource, MarkdownDocumentReaderConfig.defaultConfig())
                    .get().stream().map(Document::getText).toList();
        }
        if (lowerName.endsWith(".txt") || lowerName.endsWith(".rst")) {
            List<Document> docs = new TextReader(resource).get();
            return docs.isEmpty() ? List.of() : chunkText(docs.get(0).getText());
        }
        return null;
    }

    /** Sliding-window character chunking for formats no structural reader covers. */
    private static List<String> chunkText(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        if (text.length() <= CHUNK_SIZE) {
            return List.of(text);
        }
        List<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + CHUNK_SIZE, text.length());
            chunks.add(text.substring(start, end));
            if (end == text.length()) {
                break;
            }
            start = end - CHUNK_OVERLAP;
        }
        return chunks;
    }

    /** Expands a leading ~ and converts to an absolute normalized path. */
    private static Path expand(String path) {
        String expanded = path.startsWith("~")
                ? System.getProperty("user.home") + path.substring(1)
                : path;
        return Path.of(expanded).toAbsolutePath().normalize();
    }
}
