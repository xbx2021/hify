package com.hify.provider.adapter.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hify.common.http.LlmApiException;
import com.hify.common.http.LlmHttpClient;
import com.hify.provider.adapter.ProviderAdapter;
import com.hify.provider.dto.ChatMessage;
import com.hify.provider.dto.ChatRequest;
import com.hify.provider.dto.ChatResponse;
import com.hify.provider.dto.ConnectionTestResult;
import com.hify.provider.dto.EmbeddingRequest;
import com.hify.provider.dto.EmbeddingResponse;
import com.hify.provider.entity.Provider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

@Slf4j
@Component
@Profile("!mock")
@RequiredArgsConstructor
public class OpenAiAdapter implements ProviderAdapter {

    protected final LlmHttpClient llmHttpClient;
    protected final ObjectMapper objectMapper;

    @Override
    public List<String> supportedTypes() {
        return List.of("OPENAI");
    }

    // ── 连通性测试 ─────────────────────────────────────────────

    @Override
    public ConnectionTestResult testConnection(Provider provider, OkHttpClient testClient) {
        long start = System.currentTimeMillis();
        try {
            String body = llmHttpClient.get(modelsUrl(provider), authHeaders(provider), testClient);
            int latency = (int) (System.currentTimeMillis() - start);
            return ConnectionTestResult.ok(latency, parseDataArraySize(body));
        } catch (LlmApiException e) {
            return ConnectionTestResult.fail(e.getMessage());
        } catch (Exception e) {
            return ConnectionTestResult.fail("测试异常：" + e.getMessage());
        }
    }

    @Override
    public List<String> listModels(Provider provider, OkHttpClient client) {
        try {
            String body = llmHttpClient.get(modelsUrl(provider), authHeaders(provider), client);
            return parseDataIds(body);
        } catch (Exception e) {
            log.warn("listModels failed provider={}: {}", provider.getName(), e.getMessage());
            return List.of();
        }
    }

    // ── 同步对话 ───────────────────────────────────────────────

    @Override
    public ChatResponse chat(Provider provider, ChatRequest request) {
        try {
            String body = llmHttpClient.post(
                    chatUrl(provider),
                    authHeaders(provider),
                    buildRequestBody(request, false));
            return parseResponse(body);
        } catch (LlmApiException e) {
            log.warn("chat failed provider={}: {}", provider.getName(), e.getMessage());
            return ChatResponse.error(e.getMessage());
        }
    }

    // ── 流式对话 ───────────────────────────────────────────────

    @Override
    public ChatResponse streamChat(Provider provider, ChatRequest request, Consumer<String> onChunk) {
        StringBuilder content = new StringBuilder();
        String[] finishReason = {"stop"};
        // 流式 tool_calls 按 index 分片累积：id/name 首片给出，arguments 逐片拼接
        Map<Integer, ToolCallAccumulator> accumulators = new java.util.LinkedHashMap<>();

        llmHttpClient.stream(
                chatUrl(provider),
                authHeaders(provider),
                buildRequestBody(request, true),
                line -> {
                    if (line == null || !line.startsWith("data: ")) return;
                    String data = line.substring(6).trim();
                    if ("[DONE]".equals(data)) return;
                    String delta = parseDelta(data);
                    if (delta != null && !delta.isEmpty()) {
                        content.append(delta);
                        onChunk.accept(delta);
                    }
                    accumulateStreamToolCalls(data, accumulators);
                    String reason = parseFinishReason(data);
                    if (reason != null) finishReason[0] = reason;
                });

        ChatResponse resp = ChatResponse.of(content.toString(), finishReason[0], null);
        if (!accumulators.isEmpty()) {
            List<ChatResponse.ToolCall> toolCalls = new ArrayList<>();
            for (ToolCallAccumulator acc : accumulators.values()) {
                toolCalls.add(ChatResponse.ToolCall.of(
                        acc.id, acc.name, acc.arguments.isEmpty() ? "{}" : acc.arguments.toString()));
            }
            resp.setToolCalls(toolCalls);
            log.debug("streamChat tool_calls parsed: {}", toolCalls.size());
        }
        return resp;
    }

    /** 从单个 SSE data 分片里累积 tool_calls（OpenAI/DeepSeek 流式协议） */
    private void accumulateStreamToolCalls(String data, Map<Integer, ToolCallAccumulator> accumulators) {
        try {
            JsonNode tcs = objectMapper.readTree(data)
                    .path("choices").path(0).path("delta").path("tool_calls");
            if (!tcs.isArray()) return;
            for (JsonNode tc : tcs) {
                int index = tc.path("index").asInt(0);
                ToolCallAccumulator acc = accumulators.computeIfAbsent(index, k -> new ToolCallAccumulator());
                String id = tc.path("id").asText(null);
                if (id != null && !id.isEmpty()) acc.id = id;
                JsonNode fn = tc.path("function");
                String name = fn.path("name").asText(null);
                if (name != null && !name.isEmpty()) acc.name = name;
                String args = fn.path("arguments").asText(null);
                if (args != null) acc.arguments.append(args);
            }
        } catch (Exception e) {
            log.debug("parse stream tool_calls chunk failed: {}", e.getMessage());
        }
    }

    /** 流式工具调用分片累积器 */
    private static class ToolCallAccumulator {
        private String id;
        private String name;
        private final StringBuilder arguments = new StringBuilder();
    }

    // ── 文本向量化 /embeddings ──────────────────────────────────

    @Override
    public EmbeddingResponse embed(Provider provider, EmbeddingRequest request) {
        try {
            String body = llmHttpClient.post(
                    embeddingUrl(provider),
                    authHeaders(provider),
                    buildEmbeddingRequestBody(request));
            return parseEmbeddingResponse(body);
        } catch (LlmApiException e) {
            log.warn("embed failed provider={}: {}", provider.getName(), e.getMessage());
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("向量化响应解析失败: " + e.getMessage(), e);
        }
    }

    protected String embeddingUrl(Provider provider) {
        String base = provider.getBaseUrl().stripTrailing();
        // 兼容两种 baseUrl 写法：已含 /v1 与未含 /v1
        return base.endsWith("/v1") ? base + "/embeddings" : base + "/v1/embeddings";
    }

    protected String buildEmbeddingRequestBody(EmbeddingRequest request) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            root.put("model", request.getModelId());
            ArrayNode input = root.putArray("input");
            for (String text : request.getTexts()) {
                input.add(text);
            }
            if (request.getDimensions() != null) {
                root.put("dimensions", request.getDimensions());
            }
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new RuntimeException("构造向量化请求体失败", e);
        }
    }

    protected EmbeddingResponse parseEmbeddingResponse(String body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode data = root.path("data");
            if (!data.isArray() || data.isEmpty()) {
                throw new RuntimeException("向量化响应缺少 data 数组");
            }
            // 按 index 排序，保证与输入 texts 一一对应
            List<int[]> order = new ArrayList<>();
            for (int i = 0; i < data.size(); i++) {
                order.add(new int[]{data.get(i).path("index").asInt(i), i});
            }
            order.sort((a, b) -> Integer.compare(a[0], b[0]));

            List<float[]> vectors = new ArrayList<>();
            for (int[] o : order) {
                JsonNode emb = data.get(o[1]).path("embedding");
                float[] vec = new float[emb.size()];
                for (int i = 0; i < emb.size(); i++) {
                    vec[i] = (float) emb.get(i).asDouble();
                }
                vectors.add(vec);
            }
            JsonNode total = root.path("usage").path("total_tokens");
            Integer tokens = total.canConvertToInt() ? total.intValue() : null;
            return EmbeddingResponse.of(vectors, tokens);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("向量化响应解析失败: " + e.getMessage(), e);
        }
    }

    // ── 供子类复用的工具方法 ────────────────────────────────────

    protected String chatUrl(Provider provider) {
//        return provider.getBaseUrl().stripTrailing() + "/v1/chat/completions";
        return provider.getBaseUrl().stripTrailing() + "/chat/completions";

    }

    protected String modelsUrl(Provider provider) {
        return provider.getBaseUrl().stripTrailing() + "/v1/models";
    }

    protected Map<String, String> authHeaders(Provider provider) {
        return Map.of("Authorization", "Bearer " + getAuth(provider, "api_key"));
    }

    protected String buildRequestBody(ChatRequest request, boolean stream) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            root.put("model", request.getModelId());
            root.put("stream", stream);
            if (request.getTemperature() != null) {
                root.put("temperature", request.getTemperature().doubleValue());
            }
            if (request.getMaxTokens() != null) {
                root.put("max_tokens", request.getMaxTokens());
            }
            ArrayNode msgs = root.putArray("messages");
            for (ChatMessage m : request.getMessages()) {
                ObjectNode node = msgs.addObject();
                node.put("role", m.getRole());
                node.put("content", m.getContent() == null ? "" : m.getContent());
                // role=tool 时携带 tool_call_id，否则第二轮对话 LLM 无法关联工具结果
                if ("tool".equals(m.getRole()) && m.getToolCallId() != null) {
                    node.put("tool_call_id", m.getToolCallId());
                }
                // assistant 发出 tool_calls 时需原样回传，保持对话上下文
                if (m.getToolCalls() != null && !m.getToolCalls().isEmpty()) {
                    ArrayNode tcArray = node.putArray("tool_calls");
                    for (ChatResponse.ToolCall tc : m.getToolCalls()) {
                        ObjectNode tcNode = tcArray.addObject();
                        tcNode.put("id", tc.getId());
                        tcNode.put("type", "function");
                        ObjectNode fn = tcNode.putObject("function");
                        fn.put("name", tc.getName());
                        fn.put("arguments", tc.getArguments() == null ? "{}" : tc.getArguments());
                    }
                }
            }
            // Function Calling：把工具 schema 发给 LLM
            if (request.getTools() != null && !request.getTools().isEmpty()) {
                ArrayNode tools = root.putArray("tools");
                for (Map<String, Object> tool : request.getTools()) {
                    tools.add(objectMapper.valueToTree(tool));
                }
                root.put("tool_choice", "auto");
            }
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new RuntimeException("构造请求体失败", e);
        }
    }

    protected ChatResponse parseResponse(String body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode choice = root.path("choices").path(0);
            JsonNode message = choice.path("message");
            String content = message.path("content").asText("");
            String finishReason = choice.path("finish_reason").asText("stop");
            Integer tokens = root.path("usage").path("completion_tokens").canConvertToInt()
                    ? root.path("usage").path("completion_tokens").intValue() : null;
            ChatResponse resp = ChatResponse.of(content, finishReason, tokens);
            List<ChatResponse.ToolCall> toolCalls = parseNonStreamToolCalls(message.path("tool_calls"));
            if (!toolCalls.isEmpty()) resp.setToolCalls(toolCalls);
            return resp;
        } catch (Exception e) {
            log.warn("parseResponse failed: {}", e.getMessage());
            return ChatResponse.error("响应解析失败");
        }
    }

    /** 解析非流式响应里的 message.tool_calls */
    private List<ChatResponse.ToolCall> parseNonStreamToolCalls(JsonNode toolCallsNode) {
        List<ChatResponse.ToolCall> result = new ArrayList<>();
        if (toolCallsNode == null || !toolCallsNode.isArray()) return result;
        for (JsonNode tc : toolCallsNode) {
            String id = tc.path("id").asText(null);
            String name = tc.path("function").path("name").asText(null);
            if (name == null || name.isBlank()) continue;
            String args = tc.path("function").path("arguments").asText("{}");
            result.add(ChatResponse.ToolCall.of(id, name, args));
        }
        return result;
    }

    protected String parseDelta(String data) {
        try {
            JsonNode root = objectMapper.readTree(data);
            return root.path("choices").path(0).path("delta").path("content").asText(null);
        } catch (Exception e) {
            return null;
        }
    }

    protected String parseFinishReason(String data) {
        try {
            JsonNode reason = objectMapper.readTree(data)
                    .path("choices").path(0).path("finish_reason");
            return reason.isNull() || reason.isMissingNode() ? null : reason.asText();
        } catch (Exception e) {
            return null;
        }
    }

    protected String getAuth(Provider provider, String key) {
        Map<String, Object> auth = provider.getAuthConfig();
        if (auth == null || !auth.containsKey(key) || auth.get(key) == null) {
            throw new IllegalArgumentException("authConfig 缺少字段：" + key);
        }
        return auth.get(key).toString();
    }

    protected int parseDataArraySize(String body) {
        try {
            JsonNode data = objectMapper.readTree(body).path("data");
            return data.isArray() ? data.size() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    protected List<String> parseDataIds(String body) {
        List<String> ids = new ArrayList<>();
        try {
            JsonNode data = objectMapper.readTree(body).path("data");
            if (data.isArray()) {
                data.forEach(n -> {
                    JsonNode id = n.path("id");
                    if (!id.isMissingNode()) ids.add(id.asText());
                });
            }
        } catch (Exception e) {
            log.warn("parseDataIds failed: {}", e.getMessage());
        }
        return ids;
    }
}
