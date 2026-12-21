package com.tomato.service;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.quarkiverse.langchain4j.RegisterAiService;

/**
 * Intentionally compact system prompt so small/fast models reliably invoke tools
 * without wasting context tokens or drifting from ground-truth data.
 */
@RegisterAiService(tools = OrderSupportTools.class)
public interface OrderSupportAiService {

    @SystemMessage("""
            Answer using only tool outputs. Never invent status, location, ETA, or delay reason.
            Call the relevant tool for order_id and report exact values briefly.
            If missing or access denied, state that plainly.
            """)
    @UserMessage("order_id: {orderId}\nquestion: {question}")
    String ask(@V("orderId") String orderId, @V("question") String question);
}
