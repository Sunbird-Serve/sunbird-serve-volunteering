package org.sunbird.serve.identity.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Minimal stand-in for the Serve RC Users endpoints. */
class StubRegistry implements AutoCloseable {

    private static final ObjectMapper JSON = new ObjectMapper();

    final Map<String, ObjectNode> users = new ConcurrentHashMap<>();
    final List<String> requests = new ArrayList<>();
    volatile int createStatus = 200;
    private final HttpServer server;

    StubRegistry() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    ObjectNode add(String osid, String json) throws IOException {
        ObjectNode node = (ObjectNode) JSON.readTree(json);
        node.put("osid", osid);
        node.put("osCreatedAt", "2024-01-01T00:00:00.000Z");
        users.put(osid, node);
        return node;
    }

    private void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        synchronized (requests) {
            requests.add(method + " " + path + " " + body);
        }
        try {
            if (path.equals("/Users/search")) {
                int offset = JSON.readTree(body).path("offset").asInt();
                ArrayNode all = JSON.createArrayNode();
                if (offset == 0) {
                    users.values().forEach(all::add);
                }
                reply(ex, 200, all.toString());
            } else if (path.equals("/Users") && method.equals("POST")) {
                if (createStatus != 200) {
                    reply(ex, createStatus, "{\"error\":\"refused\"}");
                    return;
                }
                String id = "u-" + UUID.randomUUID();
                ObjectNode node = (ObjectNode) JSON.readTree(body);
                node.put("osid", id);
                node.put("osCreatedAt", "2024-01-02T00:00:00.000Z");
                users.put(id, node);
                reply(ex, 200, "{\"id\":\"sunbird-rc.registry.post\",\"result\":{\"Users\":{\"osid\":\"" + id + "\"}}}");
            } else if (path.startsWith("/Users/")) {
                String id = path.substring("/Users/".length());
                ObjectNode node = users.get(id);
                switch (method) {
                    case "GET" -> {
                        if (node == null) reply(ex, 404, "{}");
                        else reply(ex, 200, node.toString());
                    }
                    case "PUT" -> {
                        if (node == null) {
                            reply(ex, 404, "{}");
                        } else {
                            JsonNode patch = JSON.readTree(body);
                            patch.fields().forEachRemaining(e -> node.set(e.getKey(), e.getValue()));
                            reply(ex, 200, "{\"id\":\"sunbird-rc.registry.update\",\"result\":null}");
                        }
                    }
                    case "DELETE" -> {
                        users.remove(id);
                        reply(ex, 200, "{}");
                    }
                    default -> reply(ex, 405, "{}");
                }
            } else {
                reply(ex, 404, "{}");
            }
        } catch (RuntimeException e) {
            reply(ex, 500, "{\"error\":\"" + e.getMessage() + "\"}");
        }
    }

    private void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
