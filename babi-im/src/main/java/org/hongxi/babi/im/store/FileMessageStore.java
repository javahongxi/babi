package org.hongxi.babi.im.store;

import org.hongxi.babi.im.protocol.ImJson;
import org.hongxi.babi.im.protocol.MessageEvent;
import org.hongxi.babi.im.server.ImProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * append-only 文件版 {@link MessageStore}（一期单机实现）。
 *
 * <p>目录布局：
 * <pre>
 * ~/.babi/im/&lt;conversationId&gt;/messages.jsonl   一行一个 MessageEvent JSON
 * </pre>
 *
 * <p>每个会话保留三样东西：尾部 {@code window-size} 条事件的环形窗口、
 * {@code maxSeq}、窗口内的 {@code clientMsgId → event} 幂等索引。
 *
 * <p><b>启动只扫描日志尾部</b>恢复窗口与 {@code maxSeq}，不加载全量日志——这与
 * {@code JsonFileSessionRepository} 启动全量加载的做法刻意不同：IM 消息量会远超
 * 对话轮次，全量加载会拖垮启动。窗口外的区间读取顺序扫描文件（一期足够）。
 *
 * <p>崩溃安全：append 后立即 flush，{@code fsync} 可配（默认关）。未 fsync 的尾部
 * 丢失由客户端重发补齐——{@code MSG_SEND_ACK} 在落库后才回，客户端未收到 ACK 会
 * 重发同一 {@code clientMsgId}，幂等闭环成立。恢复时忽略无法解析的行并告警。
 */
public class FileMessageStore implements MessageStore {

    private static final Logger log = LoggerFactory.getLogger(FileMessageStore.class);

    private static final String LOG_FILE_NAME = "messages.jsonl";

    /** 反向读尾部时的块大小。 */
    private static final int TAIL_BLOCK_BYTES = 8192;

    private final Path root;
    private final int windowSize;
    private final boolean fsync;
    private final Map<String, ConversationLog> logs = new ConcurrentHashMap<>();

    public FileMessageStore(ImProperties properties) {
        this.root = resolveRoot(properties.getStoreDir());
        this.windowSize = Math.max(1, properties.getStore().getWindowSize());
        this.fsync = properties.getStore().isFsync();
    }

    @Override
    public AppendResult append(MessageEvent event) {
        ConversationLog conversation = conversation(event.conversationId());
        String clientMsgId = event.clientMsgId();
        if (clientMsgId != null && !clientMsgId.isBlank()) {
            MessageEvent existing = conversation.byClientMsgId.get(clientMsgId);
            if (existing != null) {
                return new AppendResult(existing, true);
            }
        }

        long serverSeq = conversation.maxSeq + 1;
        MessageEvent stored = new MessageEvent(
                serverSeq,
                event.msgId(),
                event.conversationId(),
                event.eventType(),
                event.refMsgId(),
                clientMsgId,
                event.senderId(),
                event.origin(),
                event.content(),
                event.contentType(),
                event.serverTime());
        write(conversation, stored);

        conversation.maxSeq = serverSeq;
        conversation.window.addLast(stored);
        if (clientMsgId != null && !clientMsgId.isBlank()) {
            conversation.byClientMsgId.put(clientMsgId, stored);
        }
        while (conversation.window.size() > windowSize) {
            MessageEvent evicted = conversation.window.removeFirst();
            if (evicted.clientMsgId() != null) {
                // 两参数 remove：仅当映射的仍是这条被淘汰的事件时才移除
                conversation.byClientMsgId.remove(evicted.clientMsgId(), evicted);
            }
        }
        return new AppendResult(stored, false);
    }

    @Override
    public long maxSeq(String conversationId) {
        return conversation(conversationId).maxSeq;
    }

    @Override
    public List<MessageEvent> range(String conversationId, long fromSeq, long toSeq, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        ConversationLog conversation = conversation(conversationId);
        long from = Math.max(1L, fromSeq);
        // 区间起点落在内存窗口内 → 不碰磁盘
        if (!conversation.window.isEmpty() && from >= conversation.window.getFirst().serverSeq()) {
            return fromWindow(conversation, from, toSeq, limit);
        }
        return fromFile(conversation, from, toSeq, limit);
    }

    @Override
    public Optional<MessageEvent> findByClientMsgId(String conversationId, String clientMsgId) {
        if (clientMsgId == null || clientMsgId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(conversation(conversationId).byClientMsgId.get(clientMsgId));
    }

    @Override
    public long gapFrom(String conversationId) {
        ConversationLog conversation = conversation(conversationId);
        return conversation.window.isEmpty() ? 1L : conversation.window.getFirst().serverSeq();
    }

    @Override
    public void flush() {
        for (ConversationLog conversation : logs.values()) {
            BufferedWriter writer = conversation.writer;
            if (writer == null) {
                continue;
            }
            try {
                writer.flush();
                if (fsync && conversation.channel != null) {
                    conversation.channel.force(true);
                }
            } catch (IOException e) {
                log.warn("Failed to flush IM message log {}: {}", conversation.file, e.getMessage());
            }
        }
    }

    private List<MessageEvent> fromWindow(ConversationLog conversation, long from, long toSeq, int limit) {
        List<MessageEvent> result = new ArrayList<>();
        for (MessageEvent event : conversation.window) {
            if (event.serverSeq() < from) {
                continue;
            }
            if (toSeq > 0 && event.serverSeq() > toSeq) {
                break;
            }
            result.add(event);
            if (result.size() >= limit) {
                break;
            }
        }
        return List.copyOf(result);
    }

    private List<MessageEvent> fromFile(ConversationLog conversation, long from, long toSeq, int limit) {
        if (!Files.exists(conversation.file)) {
            return List.of();
        }
        List<MessageEvent> result = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(conversation.file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null && result.size() < limit) {
                if (line.isBlank()) {
                    continue;
                }
                MessageEvent event = parse(line, conversation.file);
                if (event == null) {
                    continue;
                }
                if (event.serverSeq() < from) {
                    continue;
                }
                if (toSeq > 0 && event.serverSeq() > toSeq) {
                    break; // 文件按 serverSeq 升序追加，后续只会更大
                }
                result.add(event);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read IM message log " + conversation.file, e);
        }
        return List.copyOf(result);
    }

    private void write(ConversationLog conversation, MessageEvent event) {
        try {
            BufferedWriter writer = writer(conversation);
            writer.write(ImJson.toJson(event));
            writer.write('\n');
            writer.flush();
            if (fsync && conversation.channel != null) {
                conversation.channel.force(false);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to append IM message event to " + conversation.file, e);
        }
    }

    private BufferedWriter writer(ConversationLog conversation) throws IOException {
        if (conversation.writer == null) {
            FileOutputStream out = new FileOutputStream(conversation.file.toFile(), true);
            conversation.channel = out.getChannel();
            conversation.writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        }
        return conversation.writer;
    }

    private ConversationLog conversation(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            throw new IllegalArgumentException("conversationId is required");
        }
        return logs.computeIfAbsent(conversationId, this::open);
    }

    private ConversationLog open(String conversationId) {
        Path dir = resolveDir(conversationId);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to create IM conversation dir " + dir, e);
        }
        ConversationLog conversation = new ConversationLog(conversationId, dir.resolve(LOG_FILE_NAME));
        loadTail(conversation);
        return conversation;
    }

    /** 只读日志尾部 {@code windowSize} 行，恢复窗口、{@code maxSeq} 与幂等索引。 */
    private void loadTail(ConversationLog conversation) {
        if (!Files.exists(conversation.file)) {
            return;
        }
        for (String line : readLastLines(conversation.file, windowSize)) {
            MessageEvent event = parse(line, conversation.file);
            if (event == null) {
                continue;
            }
            conversation.window.addLast(event);
            conversation.maxSeq = Math.max(conversation.maxSeq, event.serverSeq());
            if (event.clientMsgId() != null && !event.clientMsgId().isBlank()) {
                conversation.byClientMsgId.put(event.clientMsgId(), event);
            }
        }
        if (conversation.maxSeq > 0) {
            log.info("Recovered IM conversation {}: maxSeq={}, window={}",
                    conversation.conversationId, conversation.maxSeq, conversation.window.size());
        }
    }

    private static MessageEvent parse(String line, Path file) {
        try {
            return ImJson.fromJson(line, MessageEvent.class);
        } catch (IllegalArgumentException e) {
            log.warn("Ignoring corrupted line in {}: {}", file, e.getMessage());
            return null;
        }
    }

    /**
     * 反向按块读取文件尾部最多 {@code count} 个非空行，返回值按文件顺序（seq 升序）。
     *
     * <p>只在完整行上做 UTF-8 解码，块边界截断多字节字符不会影响结果。
     */
    private static List<String> readLastLines(Path file, int count) {
        List<String> lines = new ArrayList<>();
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long position = raf.length();
            // carry：当前已读到、但行首还在更前面块里的残片（靠后，拼到下一块尾部）
            byte[] carry = new byte[0];
            while (position > 0 && lines.size() < count) {
                int blockSize = (int) Math.min(TAIL_BLOCK_BYTES, position);
                position -= blockSize;
                byte[] block = new byte[blockSize];
                raf.seek(position);
                raf.readFully(block);

                byte[] chunk = new byte[blockSize + carry.length];
                System.arraycopy(block, 0, chunk, 0, blockSize);
                System.arraycopy(carry, 0, chunk, blockSize, carry.length);

                int end = chunk.length;
                for (int i = chunk.length - 1; i >= 0 && lines.size() < count; i--) {
                    if (chunk[i] == '\n') {
                        if (end > i + 1) {
                            lines.add(0, new String(chunk, i + 1, end - i - 1, StandardCharsets.UTF_8));
                        }
                        end = i;
                    }
                }
                carry = Arrays.copyOfRange(chunk, 0, end);
            }
            if (position == 0 && carry.length > 0 && lines.size() < count) {
                lines.add(0, new String(carry, StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read tail of IM message log " + file, e);
        }
        return lines;
    }

    /** conversationId 做文件名安全化，避免目录穿越。 */
    private Path resolveDir(String conversationId) {
        String safe = conversationId.replaceAll("[\\\\/:*?\"<>|\\s]", "_").replace("..", "_");
        Path dir = root.resolve(safe).normalize();
        if (!dir.startsWith(root)) {
            throw new IllegalArgumentException("illegal conversationId: " + conversationId);
        }
        return dir;
    }

    private static Path resolveRoot(String storeDir) {
        String dir = storeDir == null || storeDir.isBlank() ? "~/.babi/im" : storeDir;
        if (dir.startsWith("~")) {
            dir = System.getProperty("user.home") + dir.substring(1);
        }
        return Paths.get(dir).toAbsolutePath().normalize();
    }

    /** 单个会话的内存态：尾部窗口 + maxSeq + 幂等索引 + append 用的写句柄。 */
    private static final class ConversationLog {

        private final String conversationId;
        private final Path file;
        private final Deque<MessageEvent> window = new ArrayDeque<>();
        private final Map<String, MessageEvent> byClientMsgId = new HashMap<>();
        private long maxSeq;
        private BufferedWriter writer;
        private FileChannel channel;

        private ConversationLog(String conversationId, Path file) {
            this.conversationId = conversationId;
            this.file = file;
        }
    }
}
