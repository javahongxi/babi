package org.hongxi.babi.im.server;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Babi IM 服务端配置（前缀 {@code babi.im}）。
 *
 * <p>M0 的长连接内核属性与 M1 的消息存储（{@code store.*}）、可靠投递
 * （{@code ack.*}）属性都在这里。
 */
@ConfigurationProperties(prefix = "babi.im")
public class ImProperties {

    /** 是否启用 IM 服务；默认关闭，关闭时不会绑定端口，对现有行为零影响。 */
    private boolean enabled = false;

    /** IM 监听端口，独立于 Web 端口，不复用 8888。 */
    private int port = 7891;

    /** WebSocket 升级路径。 */
    private String path = "/im";

    /** 握手鉴权 token；为空表示免鉴权（本地单机）。 */
    private String authToken = "";

    /** 连接建立后完成握手的超时时间（秒）。 */
    private int handshakeTimeoutSeconds = 10;

    /** 读空闲多久（秒）后向客户端发送 PING。 */
    private int heartbeatSeconds = 60;

    /** 连续多少次 PING 无响应后判定连接死亡并关闭。 */
    private int maxMissedPings = 3;

    /** 单帧最大字节数，超限回 ERROR 并关闭连接。 */
    private int maxFrameBytes = 1024 * 1024;

    /** worker 线程数；0 表示使用 Netty 默认值。 */
    private int workerThreads = 0;

    /** 消息事件日志根目录；独立于 {@code ~/.babi/sessions}，不复用 AI 会话日志。 */
    private String storeDir = "~/.babi/im";

    /** 消息存储参数。 */
    private Store store = new Store();

    /** ACK 与重传参数。 */
    private Ack ack = new Ack();

    /** Agent 接入参数（M2）。 */
    private Agent agent = new Agent();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public String getAuthToken() {
        return authToken;
    }

    public void setAuthToken(String authToken) {
        this.authToken = authToken;
    }

    public int getHandshakeTimeoutSeconds() {
        return handshakeTimeoutSeconds;
    }

    public void setHandshakeTimeoutSeconds(int handshakeTimeoutSeconds) {
        this.handshakeTimeoutSeconds = handshakeTimeoutSeconds;
    }

    public int getHeartbeatSeconds() {
        return heartbeatSeconds;
    }

    public void setHeartbeatSeconds(int heartbeatSeconds) {
        this.heartbeatSeconds = heartbeatSeconds;
    }

    public int getMaxMissedPings() {
        return maxMissedPings;
    }

    public void setMaxMissedPings(int maxMissedPings) {
        this.maxMissedPings = maxMissedPings;
    }

    public int getMaxFrameBytes() {
        return maxFrameBytes;
    }

    public void setMaxFrameBytes(int maxFrameBytes) {
        this.maxFrameBytes = maxFrameBytes;
    }

    public int getWorkerThreads() {
        return workerThreads;
    }

    public void setWorkerThreads(int workerThreads) {
        this.workerThreads = workerThreads;
    }

    public String getStoreDir() {
        return storeDir;
    }

    public void setStoreDir(String storeDir) {
        this.storeDir = storeDir;
    }

    public Store getStore() {
        return store;
    }

    public void setStore(Store store) {
        this.store = store;
    }

    public Ack getAck() {
        return ack;
    }

    public void setAck(Ack ack) {
        this.ack = ack;
    }

    public Agent getAgent() {
        return agent;
    }

    public void setAgent(Agent agent) {
        this.agent = agent;
    }

    /** 消息事件日志与内存窗口参数。 */
    public static class Store {

        /** 每会话内存窗口保留的事件条数（环形缓冲）。 */
        private int windowSize = 1000;

        /** append 后是否 fsync；默认关闭，本地优先省 IO，尾部丢失由客户端重发补齐。 */
        private boolean fsync = false;

        /** 单次 SYNC 返回的事件条数上限，客户端请求的 limit 会被裁剪到此值。 */
        private int syncLimit = 200;

        public int getWindowSize() {
            return windowSize;
        }

        public void setWindowSize(int windowSize) {
            this.windowSize = windowSize;
        }

        public boolean isFsync() {
            return fsync;
        }

        public void setFsync(boolean fsync) {
            this.fsync = fsync;
        }

        public int getSyncLimit() {
            return syncLimit;
        }

        public void setSyncLimit(int syncLimit) {
            this.syncLimit = syncLimit;
        }
    }

    /** ACK 与重传参数。 */
    public static class Ack {

        /** 下发后多久未确认触发重传（毫秒）。 */
        private long timeoutMs = 5000;

        /** 最多重传次数；超出后放弃该条目，交给客户端 SYNC 兜底。 */
        private int maxRetries = 3;

        /** pending 表扫描周期（毫秒）。 */
        private long scanIntervalMs = 1000;

        public long getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(long timeoutMs) {
            this.timeoutMs = timeoutMs;
        }

        public int getMaxRetries() {
            return maxRetries;
        }

        public void setMaxRetries(int maxRetries) {
            this.maxRetries = maxRetries;
        }

        public long getScanIntervalMs() {
            return scanIntervalMs;
        }

        public void setScanIntervalMs(long scanIntervalMs) {
            this.scanIntervalMs = scanIntervalMs;
        }
    }

    /** Agent 接入参数。 */
    public static class Agent {

        /** 是否启用 Agent 接入；关闭时 IM 只做纯消息，不触发任何 Agent 输出。 */
        private boolean enabled = false;

        /** 会话内的用户消息是否自动触发一轮 Agent 回复。 */
        private boolean autoInvoke = true;

        /** Agent 在会话里的身份（{@code MessageEvent.senderId}）。 */
        private String agentId = "babi";

        /** 模型覆盖；为空表示用全局默认模型。 */
        private String model = "";

        /** agent 线程池大小；每个线程可承载一路会话的 Agent 输出（发起阶段会短暂阻塞）。 */
        private int threads = 4;

        public int getThreads() {
            return threads;
        }

        public void setThreads(int threads) {
            this.threads = threads;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isAutoInvoke() {
            return autoInvoke;
        }

        public void setAutoInvoke(boolean autoInvoke) {
            this.autoInvoke = autoInvoke;
        }

        public String getAgentId() {
            return agentId;
        }

        public void setAgentId(String agentId) {
            this.agentId = agentId;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }
    }
}
