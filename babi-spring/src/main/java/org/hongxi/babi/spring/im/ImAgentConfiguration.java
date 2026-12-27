package org.hongxi.babi.spring.im;

import org.hongxi.babi.im.spi.AgentGateway;
import org.hongxi.babi.spring.eventbus.ToolEventBus;
import org.hongxi.babi.spring.service.BabiService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 把 AI 侧接到 IM 内核的装配。
 *
 * <p>只在 {@code babi.im.enabled=true} 时生效；IM 关闭时容器里没有 {@link AgentGateway}，
 * IM 内核退化为纯消息系统，与 {@code babi.im.agent.enabled} 的运行时开关互为两层保护。
 *
 * <p>依赖方向单向：{@code babi-spring → babi-im}。IM 内核不认识本包的任何类型，
 * 换一套 AI 实现只需提供另一个 {@link AgentGateway} Bean。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(AgentGateway.class)
@ConditionalOnProperty(prefix = "babi.im", name = "enabled", havingValue = "true")
public class ImAgentConfiguration {

    @Bean
    @ConditionalOnMissingBean(AgentGateway.class)
    public AgentGateway babiAgentGateway(BabiService babiService, ToolEventBus toolEventBus) {
        return new BabiAgentGateway(babiService, toolEventBus);
    }
}
