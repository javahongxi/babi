package org.hongxi.babi.spring.tool;

import org.hongxi.babi.spring.memory.MemoryStore;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * Cross-session long-term memory tools.
 *
 * <p>Spring AI counterpart of AgentScope Harness's {@code MemorySaveTool} /
 * {@code MemorySearchTool} / {@code MemoryGetTool}. Harness installs those plus a flush
 * middleware; here only the tools exist, so the model decides what is worth remembering
 * and no extra LLM call is made per turn.
 *
 * <p>State lives in {@link MemoryStore}: one {@code MEMORY.md} (curated, injected into the
 * system prompt by {@code MemoryContextAdvisor}) plus one daily journal per day. The store
 * is shared by every session, so a fact saved in one chat is remembered in the next.
 */
public class MemoryTool {

    private final MemoryStore store;
    private final int searchLimit;

    public MemoryTool(MemoryStore store, int searchLimit) {
        this.store = store;
        this.searchLimit = searchLimit;
    }

    @Tool(name = "memory_save", description = """
            Persist a durable fact in long-term memory so it survives this conversation. Two
            things happen: the fact is appended to today's journal and merged into MEMORY.md —
            the one memory file shared by every session of this workspace and re-read into your
            context at the start of each turn.

            ## What to save
            - Who the user is and how they work: name, role, timezone, language/tone preferences
            - Standing instructions and conventions ("commit messages in English", "use pnpm")
            - Decisions and their reasons, plus durable project facts (architecture choices,
              environments, release routines, URLs, ticket ids)
            - Open items worth resuming later ("waiting for the OKR review before continuing X")

            ## What NOT to save
            - Secrets: API keys, tokens, passwords, personal documents
            - Anything transient: the task you are doing right now, tool output, file contents
              the user can read again, one-off chit-chat
            - A duplicate of what MEMORY.md already says — the tool dedups, but do not spam it

            ## Rules
            - Save one fact per call, in a self-contained sentence (no "it", no "as above").
            - Correcting an earlier memory: pass replace with a fragment of the old entry,
              which this call then overwrites instead of duplicating.
            - Never write MEMORY.md or memory/*.md with edit_file / shell — this tool is the
              only supported way to change memory.
            """)
    public String memorySave(
            @ToolParam(description = "One self-contained fact to remember, plain text, no markdown headings")
            String content,
            @ToolParam(required = false,
                    description = "Optional fragment of an existing memory entry this fact supersedes; "
                            + "when it matches, that entry is updated in place instead of appended")
            String replace) {
        try {
            return store.save(content, replace);
        } catch (Exception e) {
            return "Error saving memory: " + e.getMessage();
        }
    }

    @Tool(name = "memory_search", description = """
            Keyword search over long-term memory: MEMORY.md plus the daily journals of this
            workspace. Use it BEFORE answering anything about earlier work, past decisions,
            dates, people, user preferences, or conventions that the current conversation
            window does not hold — the window only carries the last few turns.

            Short keywords beat full sentences. Results show file and line; call memory_get
            when a hit needs the surrounding entries.
            """)
    public String memorySearch(
            @ToolParam(description = "Keywords to look for in memory (one line, may be Chinese)") String query) {
        try {
            return store.search(query, searchLimit);
        } catch (Exception e) {
            return "Error searching memory: " + e.getMessage();
        }
    }

    @Tool(name = "memory_get", description = """
            Read a memory file of this workspace in full.
            - MEMORY.md (or omit the path): the curated long-term memory
            - memory: list the available daily journals
            - memory/YYYY-MM-DD.md: one day's raw journal entries
            """)
    public String memoryGet(
            @ToolParam(required = false,
                    description = "Path relative to the memory root: MEMORY.md, memory, or memory/YYYY-MM-DD.md")
            String path) {
        try {
            return store.get(path);
        } catch (Exception e) {
            return "Error reading memory: " + e.getMessage();
        }
    }
}
