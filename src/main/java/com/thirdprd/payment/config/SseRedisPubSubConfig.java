package com.thirdprd.payment.config;

import com.thirdprd.payment.payment.service.PaymentPushNotificationService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;

/**
 * Multi-instance SSE fan-out via Redis Pub/Sub for non-test environments.
 */
@Configuration
@Profile("!test")
@ConditionalOnProperty(name = "payment.sse.redis-pubsub.enabled", havingValue = "true", matchIfMissing = true)
public class SseRedisPubSubConfig {

    @Bean
    @ConditionalOnBean(RedisConnectionFactory.class)
    public RedisMessageListenerContainer sseRedisMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            PaymentPushNotificationService pushNotificationService) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(
                (message, pattern) -> pushNotificationService.onRedisSseMessage(
                        new String(message.getBody(), StandardCharsets.UTF_8)),
                new ChannelTopic(PaymentPushNotificationService.SSE_PUBSUB_CHANNEL)
        );
        return container;
    }
}
