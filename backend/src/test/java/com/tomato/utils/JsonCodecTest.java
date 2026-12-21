package com.tomato.utils;

import com.tomato.dtos.OrderDtos.OrderResponse;
import com.tomato.dtos.RiderDtos.RiderOfferItem;
import com.tomato.dtos.RiderDtos.RiderOffersResponse;
import com.tomato.entities.OfferStatus;
import com.tomato.entities.OrderStatus;
import com.tomato.entities.PaymentStatus;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonCodecTest {

    @Test
    void serializesAndDeserializesContractFieldsAndErrors() {
        JsonCodec codec = new JsonCodec();
        codec.jsonMapper = JsonMapper.builder().build();

        OrderResponse order = new OrderResponse(
                UUID.randomUUID(), OrderStatus.PLACED, new BigDecimal("25.50"), PaymentStatus.PENDING,
                UUID.randomUUID(), UUID.randomUUID(), null, null, BigDecimal.ONE,
                12.97, 77.59, 12.99, 77.61,
                List.of(), null, null, null, null,
                Instant.now(), null, null, null, null, null, null, null, Instant.now()
        );
        String orderJson = codec.toJson(order);
        assertTrue(orderJson.contains("\"id\":"));
        assertTrue(orderJson.contains("\"status\":\"PLACED\""));
        assertTrue(orderJson.contains("\"total\":25.50"));

        OrderResponse roundTrip = codec.fromJson(orderJson, OrderResponse.class);
        assertEquals(order.id(), roundTrip.id());
        assertEquals(order.total(), roundTrip.total());

        OrderResponse fromBytes = codec.fromBytes(orderJson.getBytes(StandardCharsets.UTF_8), OrderResponse.class);
        assertEquals(order.status(), fromBytes.status());

        RiderOffersResponse offers = new RiderOffersResponse(List.of(
                new RiderOfferItem(UUID.randomUUID(), order.id(), OfferStatus.PENDING, 1.25, Instant.now().plusSeconds(30))
        ));
        String offersJson = codec.toJson(offers);
        assertTrue(offersJson.contains("\"offers\":["));
        assertTrue(offersJson.contains("\"offer_id\":"));
        assertTrue(offersJson.contains("\"order_id\":"));

        assertThrows(IllegalArgumentException.class, () -> codec.fromJson("{bad", OrderResponse.class));
        assertThrows(IllegalArgumentException.class, () -> codec.fromBytes("{bad".getBytes(StandardCharsets.UTF_8), OrderResponse.class));
    }
}
