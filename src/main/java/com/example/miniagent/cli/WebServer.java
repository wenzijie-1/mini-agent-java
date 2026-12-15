package com.example.miniagent.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 极简 Web 层：只用 JDK 自带的 com.sun.net.httpserver.HttpServer。
 * 不新增 Maven 依赖，也不修改任何既有类的签名。
 */
public final class WebServer {

    /** TraceRecord 若缺 getter，Jackson 会报空 bean，这里关掉该失败项。 */
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false);

    private static final String INDEX_RESOURCE = "/web/index.html";

    private final HttpServer server;
    private final WebChatService service;

    private WebServer(HttpServer server, WebChatService service) {
        this.server = server;
        this.service = service;
    }

    /** 启动并返回句柄；只绑 127.0.0.1，不对外暴露。 */
    public static WebServer start(WebChatService service, int port) throws IOException {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        WebServer web = new WebServer(http, service);
        http.createContext("/", web::dispatch);
        http.setExecutor(null);
        http.start();
        return web;
    }

    public void stop() {
        server.stop(0);
    }

    // ================================================================ 路由

    private void dispatch(HttpExchange exchange) throws IOException {
        try (HttpExchange ex = exchange) {
            String path = ex.getRequestURI().getPath();
            if ("/".equals(path) || "/index.html".equals(path)) {
                writeResource(ex, INDEX_RESOURCE, "text/html; charset=UTF-8");
                return;
            }
            if ("/api/tools".equals(path)) {
                handleTools(ex);
                return;
            }
            if ("/api/chat".equals(path)) {
                handleChat(ex);
                return;
            }
            if ("/api/trace".equals(path)) {
                handleTrace(ex);
                return;
            }
            writeError(ex, 404, "not found: " + path);
        }
    }

    private void handleTools(HttpExchange ex) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tools", service.tools());
        writeJson(ex, 200, MAPPER.writeValueAsString(body));
    }

    private void handleTrace(HttpExchange ex) throws IOException {
        String sessionId = queryParam(ex.getRequestURI(), "sessionId");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sessionId", sessionId);
        body.put("records", service.trace(sessionId));
        writeJson(ex, 200, MAPPER.writeValueAsString(body));
    }

    private void handleChat(HttpExchange ex) throws IOException {
        if (!"POST".equals(ex.getRequestMethod())) {
            writeError(ex, 405, "method not allowed");
            return;
        }
        String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

        JsonNode req;
        try {
            req = MAPPER.readTree(raw);
        } catch (Exception e) {
            writeError(ex, 400, "bad json");
            return;
        }
        String sessionId = req.path("sessionId").asText("");
        String input = req.path("input").asText("");
        if (sessionId.isEmpty() || input.isEmpty()) {
            writeError(ex, 400, "sessionId / input required");
            return;
        }

        String reply;
        long start = System.currentTimeMillis();
        try {
            // 与 CLI 一致：跑一轮之前把「当前会话」告诉工具层，结束后清理。
            SessionScopedTodoTool.setCurrentSessionId(sessionId);
            reply = service.chat(sessionId, input);
        } catch (RuntimeException e) {
            // 异常不崩溃：转成可读文本回给浏览器，HTTP 仍是 200。
            reply = "【内核异常】" + e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            SessionScopedTodoTool.clearCurrentSession();
        }

        ObjectNode out = MAPPER.createObjectNode();
        out.put("sessionId", sessionId);
        out.put("reply", reply == null ? "" : reply);
        out.put("latencyMs", System.currentTimeMillis() - start);
        writeJson(ex, 200, MAPPER.writeValueAsString(out));
    }

    // ================================================================ 工具

    private static String queryParam(URI uri, String key) {
        String q = uri.getQuery();
        if (q == null) {
            return "";
        }
        for (String pair : q.split("&")) {
            int i = pair.indexOf('=');
            if (i > 0 && key.equals(pair.substring(0, i))) {
                return pair.substring(i + 1);
            }
        }
        return "";
    }

    private void writeResource(HttpExchange ex, String resourcePath, String contentType) throws IOException {
        try (InputStream in = WebServer.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                writeText(ex, 404, "resource not found: " + resourcePath);
                return;
            }
            byte[] bytes = in.readAllBytes();
            ex.getResponseHeaders().set("Content-Type", contentType);
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    private void writeJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void writeText(HttpExchange ex, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void writeError(HttpExchange ex, int status, String message) throws IOException {
        ObjectNode err = MAPPER.createObjectNode();
        err.put("error", message);
        writeJson(ex, status, MAPPER.writeValueAsString(err));
    }
}