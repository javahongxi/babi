package org.hongxi.babi.spring.config;

import org.hongxi.babi.spring.advisor.MemoryContextAdvisor;
import org.hongxi.babi.spring.advisor.NotifyingToolCallingManager;
import org.hongxi.babi.spring.advisor.PendingConfirmationRegistry;
import org.hongxi.babi.spring.advisor.ToolCallObservationAdvisor;
import org.hongxi.babi.spring.eventbus.ToolEventBus;
import org.hongxi.babi.spring.knowledge.JsonVectorStore;
import org.hongxi.babi.spring.memory.MemoryStore;
import org.hongxi.babi.spring.model.DashScopeChatModel;
import org.hongxi.babi.spring.prompt.BabiSystemPrompt;
import org.hongxi.babi.spring.session.JsonFileSessionRepository;
import org.hongxi.babi.spring.tool.CodeSearchTool;
import org.hongxi.babi.spring.tool.FetchUrlTool;
import org.hongxi.babi.spring.tool.FileEditTool;
import org.hongxi.babi.spring.tool.FileReadTool;
import org.hongxi.babi.spring.tool.GitHubApiTool;
import org.hongxi.babi.spring.tool.GlobTool;
import org.hongxi.babi.spring.tool.HttpRequestTool;
import org.hongxi.babi.spring.tool.ImageGenerationTool;
import org.hongxi.babi.spring.tool.KnowledgeTool;
import org.hongxi.babi.spring.tool.MemoryTool;
import org.hongxi.babi.spring.tool.ShellCommandTool;
import org.hongxi.babi.spring.tool.SkillTool;
import org.hongxi.babi.spring.tool.TodoWriteTool;
import org.hongxi.babi.spring.tool.WebSearchTool;
import org.hongxi.babi.spring.util.AgentUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.tool.resolution.ToolCallbackResolver;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;

/**
 * Spring configuration assembling the Spring AI 2.1 agent infrastructure.
 *
 * <p>Responsibilities:
 * <ul>
 *   <li>Resolve and prepare the workspace directory</li>
 *   <li>Create tool instances and register them with the ChatClient</li>
 *   <li>Wire the Session API (JSON-file repository) for persistent conversations</li>
 *   <li>Wire cross-session long-term memory (file store, memory tools, prompt injection)</li>
 *   <li>Build the {@link ChatClient} singleton with system prompt and advisors</li>
 *   <>Create the {@link ToolEventBus} for frontend tool-call notifications</li>
 * </ul>
 *
 * <p>A custom {@link NotifyingToolCallingManager} wraps the default ToolCallingManager
 * to publish tool-call/result events to the {@link ToolEventBus}, replacing AgentScope's
 * {@code ToolNotificationMiddleware}. {@link SessionAdvisors} (a {@code SessionTurnAdvisor}
 * + {@link SessionMemoryAdvisor} pair) with {@link EventFilter#lastN(int)} replaces the
 * context-truncation middleware; the turn advisor also fills unanswered tool calls (e.g. a
 * confirmation that never came) before each new turn so the model always sees valid history.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({AgentProperties.class, DashScopeProperties.class,
        KnowledgeProperties.class, MemoryProperties.class, ToolCallLimitsProperties.class})
public class AgentConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AgentConfiguration.class);

    /** Number of recent session events carried as history (mirrors the old context truncation). */
    private static final int HISTORY_WINDOW = 30;

    @Bean
    public Path workspacePath(AgentProperties agentProperties) {
        String resolved = AgentUtils.resolveWorkspace(agentProperties.workspace());
        Path path = Path.of(resolved);
        try {
            java.nio.file.Files.createDirectories(path);
        } catch (Exception e) {
            log.warn("Failed to create workspace directory: {}", resolved, e);
        }
        AgentUtils.initAgentsMd(path);
        log.info("Agent workspace: {}", resolved);
        return path;
    }

    @Bean
    public ToolEventBus toolEventBus() {
        log.info("ToolEventBus initialized");
        return new ToolEventBus();
    }

    @Bean
    public PendingConfirmationRegistry pendingConfirmationRegistry() {
        log.info("PendingConfirmationRegistry initialized (requiresConfirmation pause/resume)");
        return new PendingConfirmationRegistry();
    }

    @Bean
    public ChatModel chatModel(DashScopeProperties properties) {
        return new DashScopeChatModel(
                properties.apiKey(),
                properties.chat().model(),
                properties.chat().temperature(),
                properties.chat().topP(),
                properties.chat().enableSearch());
    }

    @Bean
    public JsonFileSessionRepository sessionRepository() throws Exception {
        Path dir = Path.of(AgentUtils.resolveWorkspace("~/.babi/sessions"));
        JsonFileSessionRepository repository = new JsonFileSessionRepository(dir);
        log.info("Session repository: {} (persisted sessions: loaded at startup)", dir);
        return repository;
    }

    @Bean
    public SessionService sessionService(JsonFileSessionRepository sessionRepository) {
        return DefaultSessionService.builder()
                .sessionRepository(sessionRepository)
                .build();
    }

    /**
     * Cross-session memory store (curated {@code MEMORY.md} + daily journals), kept next
     * to the session and knowledge directories rather than inside the user's workspace.
     */
    @Bean
    public MemoryStore memoryStore(MemoryProperties memoryProperties) throws Exception {
        Path dir = Path.of(AgentUtils.resolveWorkspace(memoryProperties.dir()));
        MemoryStore store = new MemoryStore(dir);
        log.info("Long-term memory store: {}", store.getRoot());
        return store;
    }

    /**
     * Custom {@link ToolCallingManager} that wraps the default implementation
     * to publish tool-call events to the {@link ToolEventBus} around execution.
     * Tool call limits are applied here as well, since registering this bean
     * makes Spring AI's {@code spring.ai.tools.limits.*} auto-configuration
     * back off ({@code @ConditionalOnMissingBean}).
     */
    @Bean
    public ToolCallingManager toolCallingManager(
            ToolCallbackResolver toolCallbackResolver,
            ToolEventBus toolEventBus,
            PendingConfirmationRegistry pendingConfirmationRegistry,
            ToolCallLimitsProperties limits) {
        DefaultToolCallingManager.Builder builder = ToolCallingManager.builder()
                .toolCallbackResolver(toolCallbackResolver)
                .onLimitExceeded(limits.onLimitExceeded());
        if (limits.maxCallsPerTool() == ToolCallLimitsProperties.UNLIMITED) {
            builder.unlimitedCallsPerTool();
        } else {
            builder.maxCallsPerTool(limits.maxCallsPerTool());
        }
        if (limits.maxTotalToolCalls() == ToolCallLimitsProperties.UNLIMITED) {
            builder.unlimitedTotalToolCalls();
        } else {
            builder.maxTotalToolCalls(limits.maxTotalToolCalls());
        }
        log.info("ToolCallingManager initialized: maxCallsPerTool={}, maxTotalToolCalls={}, onLimitExceeded={}",
                limits.maxCallsPerTool(), limits.maxTotalToolCalls(), limits.onLimitExceeded());
        return new NotifyingToolCallingManager(builder.build(), toolEventBus, pendingConfirmationRegistry);
    }

    @Bean
    public ChatClient chatClient(
            ChatModel chatModel,
            SessionService sessionService,
            ToolCallingManager toolCallingManager,
            ObjectProvider<EmbeddingModel> embeddingModelProvider,
            Path workspacePath,
            MemoryStore memoryStore,
            AgentProperties agentProperties,
            DashScopeProperties properties,
            KnowledgeProperties knowledgeProperties,
            MemoryProperties memoryProperties) {
        SkillTool skillTool = new SkillTool(workspacePath);

        List<Object> tools = new LinkedList<>();
        tools.add(skillTool);
        tools.add(new FetchUrlTool());
        tools.add(new HttpRequestTool());
        tools.add(new GitHubApiTool());
        tools.add(new FileReadTool());
        tools.add(new FileEditTool());
        tools.add(new ShellCommandTool(workspacePath.toString()));
        tools.add(new CodeSearchTool());
        tools.add(new GlobTool());
        if (agentProperties.enableTaskList()) {
            tools.add(new TodoWriteTool());
        }
        // When DashScope native search is enabled, skip the external WebSearchTool
        if (!properties.chat().enableSearch()) {
            tools.add(new WebSearchTool());
        }
        // Register ImageGenerationTool if the image model is configured
        if (properties.image() != null && properties.image().model() != null) {
            tools.add(new ImageGenerationTool(
                    properties.apiKey(),
                    properties.image().model(),
                    properties.image().promptExtend()));
        }

        // Register local knowledge base tools when enabled and an API key is available
        // (embedding goes through the OpenAI-compatible DashScope endpoint, same BYOK key as chat)
        EmbeddingModel embeddingModel = embeddingModelProvider.getIfAvailable();
        boolean knowledgeEnabled = knowledgeProperties.enabled()
                && properties.apiKey() != null && !properties.apiKey().isBlank()
                && embeddingModel != null;
        if (knowledgeProperties.enabled() && embeddingModel == null) {
            log.warn("Knowledge base enabled but no EmbeddingModel bean is available; skipping knowledge tools");
        }
        if (knowledgeEnabled) {
            try {
                JsonVectorStore vectorStore = new JsonVectorStore(
                        Path.of(AgentUtils.resolveWorkspace(knowledgeProperties.storeDir())),
                        knowledgeProperties.dimensions());
                tools.add(new KnowledgeTool(embeddingModel, vectorStore, knowledgeProperties.topK()));
                log.info("Local knowledge base enabled (store: {})", knowledgeProperties.storeDir());
            } catch (Exception e) {
                log.warn("Failed to initialize knowledge store: {}", e.getMessage());
            }
        }

        // Long-term memory: tools the model drives itself, plus MEMORY.md injection. No
        // flush/consolidation job, so an enabled store costs no extra LLM call.
        boolean memoryEnabled = memoryProperties.enabled();
        if (memoryEnabled) {
            tools.add(new MemoryTool(memoryStore, memoryProperties.searchLimit()));
        }

        String sysPrompt = BabiSystemPrompt.build(
                workspacePath.toString(),
                skillTool.getSkills().values(),
                properties.chat().enableSearch(),
                agentProperties.enableTaskList(),
                knowledgeEnabled,
                memoryEnabled);

        // Spring AI does not inject runtime state like AgentScope does,
        // so append the current date/time to the system prompt explicitly.
        String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        sysPrompt += "\n\nCurrent date and time: " + now;

        // SessionAdvisors builds the SessionTurnAdvisor (outside the loop: fills any
        // unanswered tool call before a new turn, so an abandoned confirmation can't
        // poison the next request) together with the SessionMemoryAdvisor (the history).
        List<Advisor> advisors = new ArrayList<>(SessionAdvisors.builder(sessionService)
                .memory(m -> m.eventFilter(EventFilter.lastN(HISTORY_WINDOW)))
                .build());
        advisors.add(ToolCallingAdvisor.builder()
                .toolCallingManager(toolCallingManager)
                .build());
        advisors.add(new ToolCallObservationAdvisor());
        if (memoryEnabled) {
            // ordered ahead of ToolCallingAdvisor, so memory is injected once per turn
            advisors.add(new MemoryContextAdvisor(memoryStore, memoryProperties.maxInjectionChars()));
            log.info("Long-term memory enabled (injection cap {} chars, search limit {})",
                    memoryProperties.maxInjectionChars(), memoryProperties.searchLimit());
        }

        return ChatClient.builder(chatModel)
                .defaultSystem(sysPrompt)
                .defaultAdvisors(advisors)
                .defaultTools(tools.toArray())
                .build();
    }
}
