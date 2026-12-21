package com.tomato.utils;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@ApplicationScoped
public class JsonCodec {

    @Inject
    JsonMapper jsonMapper;

    public String toJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new IllegalStateException("Failed to serialize JSON", e);
        }
    }

    public <T> T fromJson(String json, Class<T> type) {
        try {
            return jsonMapper.readValue(json, type);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Malformed JSON payload", e);
        }
    }

    public <T> T fromBytes(byte[] bytes, Class<T> type) {
        try {
            return jsonMapper.readValue(bytes, type);
        } catch (Exception e) {
            throw new IllegalArgumentException("Malformed JSON payload", e);
        }
    }
}
