package org.hongxi.babi.spring.tool;

import org.hongxi.babi.spring.util.SessionContextHolder;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tool for maintaining a structured task list for the current session.
 *
 * <p>Spring AI counterpart of AgentScope's built-in {@code enableTaskList}
 * {@code todo_write} tool. Semantics:
 * <ul>
 *   <li>Full-list-replace — the model passes the COMPLETE updated list every call</li>
 *   <li>Session-scoped state — tasks are isolated by session ID via {@link SessionContextHolder}</li>
 *   <li>Single in_progress invariant — at most one task may be in_progress at a time</li>
 * </ul>
 *
 * <p>Tasks are held in memory: they survive across turns within a session but
 * are lost on restart.
 */
public class TodoWriteTool {

    /** Per-session task storage. Outer key = sessionId, value = mutable task list. */
    private static final ConcurrentHashMap<String, List<TodoItem>> SESSION_TASKS =
            new ConcurrentHashMap<>();

    @Tool(name = "todo_write", description = """
            Create and maintain a structured task list for the current session. Tracks progress,
            organizes multi-step work, and surfaces status to the user. Pass the COMPLETE updated
            list every call — this tool replaces the whole list (it does not merge).

            ## When to use
            Use proactively when:
            - The task needs 3+ distinct steps or actions
            - The work is non-trivial and benefits from planning
            - The user gives multiple tasks (numbered or comma-separated) or asks for a todo list
            - New instructions arrive — capture them as todos
            - You start a task — mark it in_progress (only one at a time) before working
            - You finish a task — mark it completed and add any follow-ups you discovered

            ## When NOT to use
            Skip when the work is a single straightforward step (<3 trivial steps), or the request
            is purely informational/conversational, or tracking adds no value.

            ## States
            - pending     — not started
            - in_progress — actively working (exactly ONE at a time)
            - completed   — finished successfully

            ## Rules
            - Update status in real time; do not batch completions.
            - Mark completed only after the work is actually done, including any required
              verification — never based on intent.
            - Keep exactly one task in_progress while work remains.
            - If blocked or partial, keep the task in_progress and add a follow-up todo describing
              the blocker.
            - Items must be specific and actionable; break large work into smaller steps.
            - To drop a task that is no longer needed, simply omit it from the list.
            """)
    public String todoWrite(
            @ToolParam(description = "The COMPLETE updated todo list. "
                    + "Replaces the existing list entirely. "
                    + "Each item has: content (string), status (pending|in_progress|completed), "
                    + "priority (high|medium|low, optional)")
            List<TodoItem> todos) {
        String sessionId = SessionContextHolder.getSessionId();
        if (sessionId == null) {
            sessionId = "default";
        }

        List<TodoItem> items = todos == null ? List.of() : todos;

        // Validate
        int inProgress = 0;
        for (TodoItem item : items) {
            String status = normalizeStatus(item.status());
            if (status == null) {
                return "Error: invalid status '" + item.status()
                        + "' for todo '" + safe(item.content())
                        + "'. Allowed: pending, in_progress, completed.";
            }
            if ("in_progress".equals(status)) {
                inProgress++;
            }
            if (item.content() == null || item.content().isBlank()) {
                return "Error: every todo must have non-blank content.";
            }
        }
        if (inProgress > 1) {
            return "Error: at most one task may be in_progress at a time, but "
                    + inProgress + " were provided. Keep exactly one in_progress.";
        }

        // Normalize and store
        List<TodoItem> normalized = new ArrayList<>(items.size());
        for (TodoItem item : items) {
            normalized.add(new TodoItem(
                    item.content(),
                    normalizeStatus(item.status()),
                    normalizePriority(item.priority())));
        }
        SESSION_TASKS.put(sessionId, normalized);

        return render(normalized);
    }

    /**
     * Render the task list as a human-readable string.
     */
    static String render(List<TodoItem> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return "Todo list cleared (0 items).";
        }
        long open = tasks.stream()
                .filter(t -> !"completed".equals(t.status()))
                .count();
        StringBuilder sb = new StringBuilder();
        sb.append(open).append(" open todo(s):\n");
        for (TodoItem t : tasks) {
            sb.append(marker(t.status())).append(' ').append(t.content());
            if (t.priority() != null) {
                sb.append(" (priority: ").append(t.priority()).append(')');
            }
            sb.append('\n');
        }
        return sb.toString().stripTrailing();
    }

    static String marker(String status) {
        return switch (status) {
            case "completed" -> "- [x]";
            case "in_progress" -> "- [~]";
            default -> "- [ ]";
        };
    }

    private static String normalizeStatus(String status) {
        if (status == null || status.isBlank()) return "pending";
        return switch (status.trim().toLowerCase()) {
            case "pending", "in_progress", "completed" -> status.trim().toLowerCase();
            default -> null;
        };
    }

    private static String normalizePriority(String priority) {
        if (priority == null || priority.isBlank()) return null;
        return switch (priority.trim().toLowerCase()) {
            case "high", "medium", "low" -> priority.trim().toLowerCase();
            default -> null;
        };
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    /**
     * A single task item.
     *
     * @param content  task description
     * @param status   one of: pending, in_progress, completed
     * @param priority optional: high, medium, low
     */
    public record TodoItem(String content, String status, String priority) {}
}
