package com.yensf.chat.config;

import com.yensf.chat.service.BroadcastService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.adapter.MessageListenerAdapter;

@Configuration
public class RedisConfig {
    private static final Logger log = LoggerFactory.getLogger(RedisConfig.class);

    @Bean
    RedisMessageListenerContainer redisContainer(RedisConnectionFactory factory, BroadcastService broadcast) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer() {
            @Override public boolean isAutoStartup() { return false; }
        };
        container.setConnectionFactory(factory);
        MessageListenerAdapter adapter = new MessageListenerAdapter(broadcast, "onRedisMessage");
        container.addMessageListener(adapter, new ChannelTopic(BroadcastService.CHANNEL));
        container.setErrorHandler(e -> log.warn("Redis listener error (will retry): {}", e.getMessage()));
        container.setRecoveryInterval(5000);
        // Redis down must not kill startup: chat degrades to local delivery
        // (see BroadcastService). Start asynchronously and keep retrying
        // until Redis is reachable, then cross-instance fan-out begins.
        Thread starter = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    container.start();
                    log.info("Redis Pub/Sub listener started");
                    return;
                } catch (Exception e) {
                    log.warn("Redis not reachable yet, retrying in 5s: {}", e.getMessage());
                    try { Thread.sleep(5000); } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }, "redis-listener-starter");
        starter.setDaemon(true);
        starter.start();
        return container;
    }
}
