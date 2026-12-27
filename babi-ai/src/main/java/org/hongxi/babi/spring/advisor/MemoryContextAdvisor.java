package org.hongxi.babi.spring.advisor;

import org.hongxi.babi.spring.memory.MemoryStore;
import org.hongxi.babi.spring.util.AgentUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.core.Ordered;

import java.util.ArrayList;
import java.util.List;

/**
 * Injects the workspace's curated long-term memory ({@code MEMORY.md}) into the system
 * prompt, so every session starts knowing the user's preferences and past decisions.
 *
 * <p>Spring AI 2.1 ships nothing for this: {@code SessionMemoryAdvisor} only replays the
 * event log of the same session. This advisor is the counterpart of Harness's
 * {@code WorkspaceContextMiddleware} memory section.
 *
 * <p>Ordering is the whole design. Advisors run by ascending order, so this one sits
 * between {@code SessionTurnAdvisor} (+200) and {@code ToolCallingAdvisor} (+300): it runs
 * <b>once per turn</b>, not once per tool-calling round, which keeps MEMORY.md in the
 * prompt exactly once however many tools the turn calls. {@code PromptHistory} then
 * deduplicates system messages by text, so the injected block stays byte-stable across
 * rounds and prompt caching keeps working.
 *
 * <p>The memory text is merged into the existing system message instead of being added as
 * a second one — DashScope expects a single leading system message. It is read per
 * request, so a {@code memory_save} is visible from the next turn on.
 */
public class MemoryContextAdvisor implements BaseAdvisor {

    private static final Logger log = LoggerFactory.getLogger(MemoryContextAdvisor.class);

    /** After SessionTurnAdvisor (+200), before the tool-calling loop (+300). */
    private static final int DEFAULT_ORDER = Ordered.HIGHEST_PRECEDENCE + 250;

    private final MemoryStore store;
    private final int maxInjectionChars;

    public MemoryContextAdvisor(MemoryStore store, int maxInjectionChars) {
        this.store = store;
        this.maxInjectionChars = maxInjectionChars;
    }

    @Override
    public int getOrder() {
        return DEFAULT_ORDER;
    }

    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        String memory = store.readMemory();
        if (memory.isBlank()) {
            return request;
        }

        String block = render(AgentUtils.truncate(memory, maxInjectionChars));
        List<Message> messages = new ArrayList<>(request.prompt().getInstructions());
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i) instanceof SystemMessage system) {
                messages.set(i, new SystemMessage(system.getText() + block));
                log.debug("Injected {} chars of MEMORY.md into the system prompt", memory.length());
                return request.mutate()
                        .prompt(request.prompt().mutate().messages(messages).build())
                        .build();
            }
        }
        // no system prompt on this request: inject the memory block as one
        messages.add(0, new SystemMessage(block.stripLeading()));
        return request.mutate()
                .prompt(request.prompt().mutate().messages(messages).build())
                .build();
    }

    @Override
    public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
        // read-only advisor
        return response;
    }

    private static String render(String memory) {
        return """

                === LONG-TERM MEMORY (persisted across sessions) ===
                Facts you recorded in earlier conversations of this workspace. Trust them over
                your guesses about the user; when one is stale, correct it with
                memory_save(replace=...). They are truncated here — call
                memory_search / memory_get for anything older.

                %s
                """.formatted(memory);
    }
}
