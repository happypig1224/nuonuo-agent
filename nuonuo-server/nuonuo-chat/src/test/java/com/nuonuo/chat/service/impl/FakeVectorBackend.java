package com.nuonuo.chat.service.impl;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * 测试专用的向量后端替身：基于 JDK 内置 {@link HttpServer}，同时模拟
 * 嵌入服务（{@code POST /embeddings}）与 Milvus RESTful API（{@code POST /v2/vectordb/**}）。
 *
 * <p>不引入任何第三方 Mock 依赖，绑定回环地址的随机端口，测试间互不干扰。
 * 按 operation 预置响应，未预置的 operation 回落为 {@code {"code":0,"data":{}}}，
 * 并按调用顺序记录 operation 与请求体，供断言请求链路。
 */
final class FakeVectorBackend {

    private static final int DEFAULT_DIMENSION = 1024;
    private static final String MILVUS_PREFIX = "/v2/vectordb/";
    private static final String DEFAULT_MILVUS_RESPONSE = "{\"code\":0,\"data\":{}}";

    private final HttpServer server;
    private final Map<String, String> stubs = new ConcurrentHashMap<>();
    private final List<String> operations = new CopyOnWriteArrayList<>();
    private final List<String> requestBodies = new CopyOnWriteArrayList<>();
    private volatile int embeddingDimension = DEFAULT_DIMENSION;

    private FakeVectorBackend(HttpServer server) {
        this.server = server;
    }

    static FakeVectorBackend start() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        FakeVectorBackend backend = new FakeVectorBackend(server);
        server.createContext("/", backend::handle);
        server.start();
        return backend;
    }

    void stop() {
        server.stop(0);
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** 为指定 Milvus operation（如 {@code entities/search}）预置响应体 */
    void stub(String operation, String responseBody) {
        stubs.put(operation, responseBody);
    }

    /** 让嵌入服务返回指定维度的向量，用于验证维度校验 */
    void stubEmbeddingDimension(int dimension) {
        this.embeddingDimension = dimension;
    }

    /** 按调用顺序返回 Milvus 侧收到的 operation 列表 */
    List<String> operations() {
        return new ArrayList<>(operations);
    }

    /** 按调用顺序返回 Milvus 侧收到的请求体 */
    List<String> requestBodies() {
        return new ArrayList<>(requestBodies);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

            if (path.startsWith("/embeddings")) {
                respond(exchange, 200, embeddingPayload(embeddingDimension));
                return;
            }
            if (path.startsWith(MILVUS_PREFIX)) {
                String operation = path.substring(MILVUS_PREFIX.length());
                operations.add(operation);
                requestBodies.add(body);
                respond(exchange, 200, stubs.getOrDefault(operation, DEFAULT_MILVUS_RESPONSE));
                return;
            }
            respond(exchange, 404, "{}");
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String embeddingPayload(int dimension) {
        String values = IntStream.range(0, dimension)
                .mapToObj(i -> "0.01")
                .collect(Collectors.joining(","));
        return "{\"data\":[{\"embedding\":[" + values + "]}]}";
    }
}
