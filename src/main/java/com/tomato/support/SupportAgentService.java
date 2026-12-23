package com.tomato.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.auth.AuthPrincipal;
import com.tomato.common.ApiException;
import com.tomato.config.AppProperties;
import com.tomato.orders.OrderRecord;
import com.tomato.orders.OrderRepository;
import com.tomato.orders.OrderStateMachine;
import com.tomato.support.SupportDtos.SupportAskRequest;
import com.tomato.support.SupportDtos.SupportAskResponse;
import com.tomato.support.SupportTools.SupportToolContext;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/**
 * OpenAI-compatible Chat Completions tool-calling agent.
 * Works identically with local Ollama (http://localhost:11434/v1) and production Gemini API
 * (https://generativelanguage.googleapis.com/v1beta/openai) via env vars only.
 */
@Service
public class SupportAgentService {

    private static final Logger log = LoggerFactory.getLogger(SupportAgentService.class);

    private static final String SYSTEM_PROMPT = """
            You are Tomato Live's order support assistant.
            ALWAYS call the provided tools before answering any question about an order.
            NEVER invent, guess, or alter an order status, rider ID, ETA, or delay reason.
            If a tool returns ORDER_NOT_FOUND, FORBIDDEN, or NO_ORDERS_FOR_CALLER, state that clearly.
            Keep answers short, factual, and grounded strictly in the tool output.
            """;

    private final SupportTools supportTools;
    private final OrderRepository orderRepository;
    private final OrderStateMachine stateMachine;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;
    private final RestClient restClient;

    public SupportAgentService(
            SupportTools supportTools,
            OrderRepository orderRepository,
            OrderStateMachine stateMachine,
            ObjectMapper objectMapper,
            AppProperties properties
    ) {
        this.supportTools = supportTools;
        this.orderRepository = orderRepository;
        this.stateMachine = stateMachine;
        this.objectMapper = objectMapper;
        this.properties = properties;

        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(Math.max(5, properties.llm().timeoutSeconds())));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    public SupportAskResponse ask(AuthPrincipal actor, SupportAskRequest request) {
        // Explicit order_id ownership check before involving the LLM.
        if (request.orderId() != null) {
            OrderRecord order = orderRepository.findById(request.orderId())
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));
            stateMachine.requireReadAccess(order, actor);
        }

        SupportToolContext ctx = new SupportToolContext();
        String userMessage = request.orderId() != null
                ? "Order ID: " + request.orderId() + "\nQuestion: " + request.question()
                : request.question();

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", SYSTEM_PROMPT));
        messages.add(Map.of("role", "user", "content", userMessage));

        String answer = null;
        boolean fallback = false;
        try {
            answer = runToolLoop(actor, messages, ctx);
        } catch (RuntimeException ex) {
            log.warn("LLM support call failed ({}); returning deterministic tool-grounded fallback", ex.getMessage());
            fallback = true;
        }

        // Guarantee grounding even if a small local model skipped calling a tool or the LLM was unavailable.
        if (ctx.orderId == null && ctx.calls.isEmpty()) {
            if (request.orderId() != null) {
                supportTools.getOrderSnapshot(actor, request.orderId(), ctx);
                supportTools.getOrderEvents(actor, request.orderId(), ctx);
            } else {
                supportTools.getMyLatestOrder(actor, ctx);
            }
        }

        if (fallback || answer == null || answer.isBlank()) {
            answer = buildGroundedFallbackAnswer(ctx);
        }

        return new SupportAskResponse(
                answer,
                ctx.orderId,
                ctx.status,
                ctx.delayReason,
                List.copyOf(ctx.calls),
                fallback
        );
    }

    private String runToolLoop(AuthPrincipal actor, List<Map<String, Object>> messages, SupportToolContext ctx) {
        String baseUrl = properties.llm().baseUrl().replaceAll("/+$", "");
        String endpoint = baseUrl + "/chat/completions";
        int maxRounds = Math.max(1, properties.llm().maxToolRounds());

        for (int round = 0; round < maxRounds; round++) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", properties.llm().model());
            body.put("messages", messages);
            body.put("tools", toolDefinitions());
            body.put("tool_choice", "auto");
            body.put("temperature", 0);

            String rawResponse = restClient.post()
                    .uri(endpoint)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.llm().apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode root = readJson(rawResponse);
            JsonNode message = root.path("choices").path(0).path("message");
            JsonNode toolCalls = message.path("tool_calls");

            if (toolCalls.isArray() && !toolCalls.isEmpty()) {
                messages.add(objectMapper.convertValue(message, Map.class));
                for (JsonNode call : toolCalls) {
                    String callId = call.path("id").asText("call_" + round);
                    String toolName = call.path("function").path("name").asText("");
                    JsonNode rawArgs = call.path("function").path("arguments");
                    JsonNode argsNode = parseArguments(rawArgs);

                    Map<String, Object> toolResult = executeTool(actor, toolName, argsNode, ctx);
                    Map<String, Object> toolMessage = new LinkedHashMap<>();
                    toolMessage.put("role", "tool");
                    toolMessage.put("tool_call_id", callId);
                    toolMessage.put("content", writeJson(toolResult));
                    messages.add(toolMessage);
                }
                continue;
            }
            return message.path("content").asText("").trim();
        }
        return null;
    }

    private Map<String, Object> executeTool(AuthPrincipal actor, String name, JsonNode args, SupportToolContext ctx) {
        return switch (name) {
            case "get_order_snapshot" -> {
                UUID orderId = parseUuid(args.path("order_id").asText(""));
                if (orderId == null) {
                    yield Map.of("found", false, "error", "INVALID_ORDER_ID");
                }
                yield supportTools.getOrderSnapshot(actor, orderId, ctx);
            }
            case "get_order_events" -> {
                UUID orderId = parseUuid(args.path("order_id").asText(""));
                if (orderId == null) {
                    yield Map.of("found", false, "error", "INVALID_ORDER_ID");
                }
                yield supportTools.getOrderEvents(actor, orderId, ctx);
            }
            case "get_my_latest_order" -> supportTools.getMyLatestOrder(actor, ctx);
            default -> Map.of("found", false, "error", "UNKNOWN_TOOL");
        };
    }

    private String buildGroundedFallbackAnswer(SupportToolContext ctx) {
        if (ctx.orderId == null || ctx.status == null) {
            return "I could not find an order you are authorized to view.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Order ").append(ctx.orderId).append(" is currently ").append(ctx.status).append(".");
        if (ctx.etaSeconds != null && ctx.etaSeconds > 0) {
            long mins = Math.max(1, Math.round(ctx.etaSeconds / 60.0));
            sb.append(" Estimated arrival is about ").append(mins).append(" min.");
        } else if (Integer.valueOf(0).equals(ctx.etaSeconds)) {
            sb.append(" It has been delivered.");
        }
        if (ctx.delayExplanation != null && !ctx.delayExplanation.isBlank()) {
            sb.append(" ").append(ctx.delayExplanation);
        }
        return sb.toString();
    }

    private List<Map<String, Object>> toolDefinitions() {
        return List.of(
                functionTool(
                        "get_order_snapshot",
                        "Fetch real-time status, ETA, payment status, and delay reason for an order the caller owns.",
                        Map.of(
                                "type", "object",
                                "properties", Map.of(
                                        "order_id", Map.of("type", "string", "description", "UUID of the order")
                                ),
                                "required", List.of("order_id")
                        )
                ),
                functionTool(
                        "get_order_events",
                        "Fetch chronological audit events for an order to diagnose why it is delayed.",
                        Map.of(
                                "type", "object",
                                "properties", Map.of(
                                        "order_id", Map.of("type", "string", "description", "UUID of the order")
                                ),
                                "required", List.of("order_id")
                        )
                ),
                functionTool(
                        "get_my_latest_order",
                        "Fetch the caller's most recent order snapshot when no order_id was provided.",
                        Map.of("type", "object", "properties", Map.of())
                )
        );
    }

    private Map<String, Object> functionTool(String name, String description, Map<String, Object> parameters) {
        return Map.of(
                "type", "function",
                "function", Map.of(
                        "name", name,
                        "description", description,
                        "parameters", parameters
                )
        );
    }

    private JsonNode parseArguments(JsonNode rawArgs) {
        if (rawArgs == null || rawArgs.isNull()) {
            return objectMapper.createObjectNode();
        }
        // OpenAI/Gemini send JSON strings; some Ollama versions send a JSON object directly.
        if (rawArgs.isTextual()) {
            String text = rawArgs.asText();
            return text.isBlank() ? objectMapper.createObjectNode() : readJson(text);
        }
        return rawArgs;
    }

    private UUID parseUuid(String raw) {
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private JsonNode readJson(String raw) {
        try {
            return objectMapper.readTree(raw);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to parse LLM JSON payload", ex);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }
}
