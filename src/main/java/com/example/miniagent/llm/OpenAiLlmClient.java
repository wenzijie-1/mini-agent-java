package com.example.miniagent.llm;

import com.example.miniagent.domain.AgentConfig;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 生产实现：调用 OpenAI 兼容的 /v1/chat/completions 接口。
 * 只使用 JDK 自带 java.net.http.HttpClient，无第三方 HTTP 库。
 */
public class OpenAiLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiLlmClient.class);

    /** 异常信息里带上的响应体片段长度。 */
    private static final int PREVIEW_LEN = 500;

    /** 重试基础间隔：第 n 次失败后等待 RETRY_BASE_SLEEP_MS * n。 */
    private static final long RETRY_BASE_SLEEP_MS = 500L;

    private final AgentConfig cfg;
    private final HttpClient httpClient;
    private final ObjectMapper mapper;

    public OpenAiLlmClient(AgentConfig cfg) {
        this.cfg = Objects.requireNonNull(cfg, "AgentConfig 不能为 null");
        this.mapper = new ObjectMapper();
        long timeoutSeconds = effectiveTimeoutSeconds();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    @Override
    public String chat(List<ChatMessage> messages, String toolsSchemaJson) throws LlmException {
        Objects.requireNonNull(messages, "messages 不能为 null");

        int retryCount = Math.max(0, cfg.getRetryCount());
        int maxAttempts = retryCount + 1;
        LlmException lastError = null;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return doChat(messages, toolsSchemaJson);
            } catch (LlmException e) {
                lastError = e;
                log.warn("LLM 调用失败（第 {}/{} 次）: {}", attempt, maxAttempts, e.getMessage());
                if (attempt < maxAttempts) {
                    // 每次间隔 500ms * 尝试次数
                    sleep(RETRY_BASE_SLEEP_MS * attempt);
                }
            }
        }
        throw new LlmException("LLM 调用失败，已重试 " + retryCount + " 次："
                + (lastError == null ? "未知错误" : lastError.getMessage()), lastError);
    }

    // ==================== 单次请求 ====================

    private String doChat(List<ChatMessage> messages, String toolsSchemaJson) {
        String url = normalizeBaseUrl(cfg.getBaseUrl()) + "/v1/chat/completions";
        String requestBody = buildRequestBody(messages, toolsSchemaJson);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(effectiveTimeoutSeconds()))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + (cfg.getApiKey() == null ? "" : cfg.getApiKey()))
                .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                .build();

        log.debug("POST {} , body={}", url, requestBody);

        try {
            HttpResponse<String> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new LlmException("LLM 请求失败，HTTP 状态码 " + response.statusCode()
                        + "，响应片段: " + preview(response.body()));
            }
            return extractContent(response.body());
        } catch (LlmException e) {
            throw e;
        } catch (IOException e) {
            throw new LlmException("LLM 网络异常: " + e.getClass().getSimpleName() + " - " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("LLM 请求被中断: " + e.getMessage(), e);
        }
    }

    // ==================== 请求体构造 ====================

    private String buildRequestBody(List<ChatMessage> messages, String toolsSchemaJson) {
        ObjectNode root = mapper.createObjectNode();
        root.put("model", cfg.getModel());
        root.put("temperature", 0);

        ArrayNode array = root.putArray("messages");
        for (ChatMessage message : buildEffectiveMessages(messages, toolsSchemaJson)) {
            ObjectNode node = array.addObject();
            node.put("role", message.getRole());
            node.put("content", message.getContent());
        }

        try {
            return mapper.writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new LlmException("构造 LLM 请求体失败: " + e.getMessage(), e);
        }
    }

    /**
     * 把 toolsSchemaJson 注入到 system 消息中（拼在输出格式说明之后）：
     * - 调用方已传入 system 消息 → 保留它作为前缀，后接「输出格式说明 + 工具清单」；
     * - 调用方未传入 system 消息 → 直接使用 SystemPrompt.render(toolsSchemaJson) 作为 system 消息（放在最前）。
     * 因此调用方自己传入的 system 消息里不要再重复拼工具清单，避免重复注入。
     */
    private List<ChatMessage> buildEffectiveMessages(List<ChatMessage> messages, String toolsSchemaJson) {
        List<ChatMessage> result = new ArrayList<>(messages.size() + 1);
        boolean systemConsumed = false;

        for (ChatMessage message : messages) {
            if (!systemConsumed && "system".equals(message.getRole())) {
                result.add(ChatMessage.system(SystemPrompt.render(message.getContent(), toolsSchemaJson)));
                systemConsumed = true;
            } else {
                result.add(message);
            }
        }
        if (!systemConsumed) {
            result.add(0, ChatMessage.system(SystemPrompt.render(toolsSchemaJson)));
        }
        return result;
    }

    // ==================== 响应解析 ====================

    private String extractContent(String responseBody) {
        try {
            JsonNode root = mapper.readTree(responseBody);
            JsonNode choices = root.get("choices");
            if (choices == null || !choices.isArray() || choices.isEmpty()) {
                throw new LlmException("LLM 响应缺少 choices 字段，响应片段: " + preview(responseBody));
            }
            JsonNode message = choices.get(0).get("message");
            if (message == null || message.isNull()) {
                throw new LlmException("LLM 响应缺少 choices[0].message，响应片段: " + preview(responseBody));
            }
            JsonNode content = message.get("content");
            if (content == null || content.isNull()) {
                throw new LlmException("LLM 响应 choices[0].message.content 为空，响应片段: " + preview(responseBody));
            }
            return content.asText();
        } catch (JsonProcessingException e) {
            throw new LlmException("解析 LLM 响应失败: " + e.getMessage()
                    + "，响应片段: " + preview(responseBody), e);
        }
    }

    // ==================== 小工具 ====================

    private long effectiveTimeoutSeconds() {
        return cfg.getTimeoutSeconds() > 0 ? cfg.getTimeoutSeconds() : 60L;
    }

    private String normalizeBaseUrl(String baseUrl) {
        String url = baseUrl == null ? "" : baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    private String preview(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > PREVIEW_LEN ? text.substring(0, PREVIEW_LEN) : text;
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("重试等待被中断: " + e.getMessage(), e);
        }
    }
}