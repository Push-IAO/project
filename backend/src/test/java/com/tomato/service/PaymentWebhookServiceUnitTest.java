package com.tomato.service;

import com.tomato.advice.ApiException;
import com.tomato.config.TomatoConfig;
import com.tomato.dtos.PaymentDtos.PaymentWebhookData;
import com.tomato.dtos.PaymentDtos.PaymentWebhookEvent;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.PaymentStatus;
import com.tomato.repositories.OrderRepository;
import com.tomato.repositories.OrderRepository.OrderPaymentView;
import com.tomato.repositories.PaymentEventRepository;
import com.tomato.utils.JsonCodec;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PaymentWebhookServiceUnitTest {

    private static TomatoConfig webhookConfig(String secret) {
        return new TomatoConfig() {
            @Override public JwtConfig jwt() { return null; }
            @Override public EvalConfig eval() { return null; }
            @Override public DispatchConfig dispatch() { return null; }
            @Override public BatchingConfig batching() { return null; }
            @Override public SurgeConfig surge() { return null; }
            @Override public RateLimitConfig rateLimit() { return null; }
            @Override public AiConfig ai() { return null; }
            @Override
            public PaymentsConfig payments() {
                return new PaymentsConfig() {
                    @Override public String webhookSecret() { return secret; }
                    @Override public long maxSkewSeconds() { return 300; }
                };
            }
        };
    }

    private static String sign(String secret, long ts, String rawBody) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] sig = mac.doFinal((ts + "." + rawBody).getBytes(StandardCharsets.UTF_8));
        return "t=" + ts + ",v1=" + HexFormat.of().formatHex(sig);
    }

    @Test
    void handleWebhookRejectsInvalidSignatureWith401() {
        PaymentWebhookService svc = new PaymentWebhookService();
        svc.config = webhookConfig("whsec_test");

        ApiException ex = assertThrows(ApiException.class,
                () -> svc.handleWebhook("t=1,v1=deadbeef", "{}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(401, ex.getStatus());
        assertEquals("INVALID_SIGNATURE", ex.getCode());
    }

    @Test
    void handleWebhookRejectsMalformedPayloadWith400() throws Exception {
        String body = "{\"id\":\"\",\"type\":\"\"}";
        long nowSec = Instant.now().getEpochSecond();
        PaymentWebhookService svc = new PaymentWebhookService();
        svc.config = webhookConfig("whsec_test");
        svc.json = new JsonCodec() {
            @Override
            public <T> T fromBytes(byte[] bytes, Class<T> type) {
                return type.cast(new PaymentWebhookEvent("", "", null));
            }
        };

        ApiException ex = assertThrows(ApiException.class,
                () -> svc.handleWebhook(sign("whsec_test", nowSec, body), body.getBytes(StandardCharsets.UTF_8)));
        assertEquals(400, ex.getStatus());
        assertEquals("INVALID_WEBHOOK_PAYLOAD", ex.getCode());
    }

    @Test
    void processInSingleTxReturnsDuplicateWithoutOrderMutation() {
        UUID orderId = UUID.randomUUID();
        int[] markCalls = {0};
        PaymentWebhookService svc = new PaymentWebhookService();
        svc.orderRepository = new OrderRepository() {
            @Override
            public Optional<OrderPaymentView> findPaymentView(UUID id) {
                return Optional.of(new OrderPaymentView(orderId, OrderStatus.PLACED, null, new BigDecimal("15.00"), PaymentStatus.PENDING));
            }
            @Override
            public boolean atomicMarkPaymentSucceeded(UUID id, Instant now) {
                markCalls[0]++;
                return true;
            }
        };
        svc.paymentEventRepository = new PaymentEventRepository() {
            @Override
            public boolean insertIfAbsent(UUID id, String eventId, String eventType, UUID oid, BigDecimal amount, long ts, String json, String status, Instant now) {
                return false;
            }
        };

        PaymentWebhookEvent evt = new PaymentWebhookEvent("evt_dup", "payment.succeeded", new PaymentWebhookData(orderId, new BigDecimal("15.00")));
        var outcome = svc.processInSingleTx(evt, 1_700_000_000L, "{}", Instant.now());
        assertEquals("DUPLICATE", outcome.ack().status());
        assertNull(outcome.trackingEvent());
        assertEquals(0, markCalls[0]);
    }

    @Test
    void processInSingleTxThrows404OnMissingOrderAnd409OnAmountMismatch() {
        UUID orderId = UUID.randomUUID();
        List<String> recordedStatuses = new java.util.ArrayList<>();
        PaymentWebhookService svc = new PaymentWebhookService();
        svc.paymentEventRepository = new PaymentEventRepository() {
            @Override
            public boolean insertIfAbsent(UUID id, String eventId, String eventType, UUID oid, BigDecimal amount, long ts, String json, String status, Instant now) {
                recordedStatuses.add(status);
                return true;
            }
        };
        svc.orderRepository = new OrderRepository() {
            @Override
            public Optional<OrderPaymentView> findPaymentView(UUID id) {
                return Optional.empty();
            }
        };

        PaymentWebhookEvent evt = new PaymentWebhookEvent("evt_nf", "payment.succeeded", new PaymentWebhookData(orderId, new BigDecimal("15.00")));
        ApiException nf = assertThrows(ApiException.class, () -> svc.processInSingleTx(evt, 1L, "{}", Instant.now()));
        assertEquals(404, nf.getStatus());
        assertEquals("ORDER_NOT_FOUND", nf.getCode());

        svc.orderRepository = new OrderRepository() {
            @Override
            public Optional<OrderPaymentView> findPaymentView(UUID id) {
                return Optional.of(new OrderPaymentView(orderId, OrderStatus.PLACED, null, new BigDecimal("99.99"), PaymentStatus.PENDING));
            }
        };
        PaymentWebhookEvent mismatchEvt = new PaymentWebhookEvent("evt_mm", "payment.succeeded", new PaymentWebhookData(orderId, new BigDecimal("15.00")));
        ApiException mm = assertThrows(ApiException.class, () -> svc.processInSingleTx(mismatchEvt, 1L, "{}", Instant.now()));
        assertEquals(409, mm.getStatus());
        assertEquals("AMOUNT_MISMATCH", mm.getCode());
        assertEquals(List.of("ORDER_NOT_FOUND", "AMOUNT_MISMATCH"), recordedStatuses);
    }

    @Test
    void processInSingleTxRecordsIgnoredForUnsupportedEventType() {
        List<String> statuses = new java.util.ArrayList<>();
        PaymentWebhookService svc = new PaymentWebhookService();
        svc.paymentEventRepository = new PaymentEventRepository() {
            @Override
            public boolean insertIfAbsent(UUID id, String eventId, String eventType, UUID oid, BigDecimal amount, long ts, String json, String status, Instant now) {
                statuses.add(status);
                return true;
            }
        };
        PaymentWebhookEvent evt = new PaymentWebhookEvent("evt_other", "payment.refunded", null);
        var outcome = svc.processInSingleTx(evt, 1L, "{}", Instant.now());
        assertEquals("IGNORED", outcome.ack().status());
        assertEquals(List.of("IGNORED"), statuses);
    }
}
