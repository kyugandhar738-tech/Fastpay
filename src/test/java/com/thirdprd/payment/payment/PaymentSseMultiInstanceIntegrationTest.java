package com.thirdprd.payment.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.payment.event.PaymentSucceededEvent;
import com.thirdprd.payment.payment.service.PaymentPushNotificationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

class PaymentSseMultiInstanceIntegrationTest {

    @Test
    void testSseTimeoutAlignedTo300Seconds() {
        PaymentPushNotificationService service = new PaymentPushNotificationService();
        assertEquals(300_000L, service.getSseTimeoutMs());
        SseEmitter emitter = service.subscribe(UUID.randomUUID());
        assertEquals(300_000L, emitter.getTimeout());
    }

    @Test
    void testMultiInstanceRedisPubSubRelayAndLoopbackExclusion() throws Exception {
        StringRedisTemplate redisTemplate = Mockito.mock(StringRedisTemplate.class);
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        PaymentPushNotificationService nodeA = new PaymentPushNotificationService();
        ReflectionTestUtils.setField(nodeA, "redisTemplate", redisTemplate);
        ReflectionTestUtils.setField(nodeA, "environment", prodEnv);
        nodeA.setObjectMapper(new ObjectMapper());

        PaymentPushNotificationService nodeB = new PaymentPushNotificationService();
        nodeB.setObjectMapper(new ObjectMapper());

        UUID paymentId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        nodeB.subscribe(paymentId);
        assertEquals(1, nodeB.getSubscriberCount(paymentId));

        // Node A handles payment success -> broadcasts to Redis Pub/Sub
        nodeA.handlePaymentSucceeded(new PaymentSucceededEvent(paymentId, orderId, UUID.randomUUID(), "pay_pubsub_1"));

        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate).convertAndSend(eq(PaymentPushNotificationService.SSE_PUBSUB_CHANNEL), jsonCaptor.capture());

        String publishedJson = jsonCaptor.getValue();
        assertTrue(publishedJson.contains(nodeA.getInstanceNodeId()));
        assertTrue(publishedJson.contains("SUCCEEDED"));

        // Loopback on Node A ignores its own message cleanly
        nodeA.subscribe(paymentId);
        nodeA.onRedisSseMessage(publishedJson);
        assertEquals(1, nodeA.getSubscriberCount(paymentId), "Origin node must ignore loopback Pub/Sub echo");

        // Node B delivers terminal SUCCEEDED message cleanly to its subscriber and completes/cleans up emitter
        assertDoesNotThrow(() -> nodeB.onRedisSseMessage(publishedJson));
        assertEquals(0, nodeB.getSubscriberCount(paymentId), "Terminal status event completes and cleans up local emitter");
    }
}
