package com.example.demo.notifications.infrastructure.redis;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.util.List;

/**
 * Wires the Redis Pub/Sub listener container subscribing this replica to the
 * shared static SSE channels once at startup.
 */
@Configuration
@EnableConfigurationProperties(SseRedisProperties.class)
public class SseRedisConfig {

    @Bean
    RedisMessageListenerContainer sseRedisMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            RedisSseMessageListener messageListener,
            SseRedisProperties properties) {
        SseRedisProperties.Channels channels = properties.channels();
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(
                messageListener,
                List.of(
                        new ChannelTopic(channels.notifications()),
                        new ChannelTopic(channels.comments()),
                        new ChannelTopic(channels.evictions())
                )
        );
        return container;
    }
}
