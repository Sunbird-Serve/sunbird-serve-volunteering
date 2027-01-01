package org.sunbird.serve.identity.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal stand-in for the Keycloak Admin API calls the migration reads. Records every request. */
class StubKeycloak implements AutoCloseable {

    private static final ObjectMapper JSON = new ObjectMapper();

    final Map<String, ObjectNode> accounts = new LinkedHashMap<>();
    final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private final HttpServer server;

    StubKeycloak() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    ObjectNode add(String id, String email, boolean verified, boolean enabled) {
        ObjectNode n = JSON.createObjectNode();
        n.put("id", id);
        n.put("username", email == null ? id : email);
        if (email != null) {
            n.put("email", email);
        }
        n.put("emailVerified", verified);
        n.put("enabled", enabled);
        n.put("createdTimestamp", 1_700_000_000_000L);
        synchronized (accounts) {
            accounts.put(id, n);
        }
        return n;
    }

    /** Requests that are not GET, other than the token request. Must stay empty: the migration only reads. */
    List<String> writes() {
        synchronized (requests) {
            return requests.stream().filter(r -> !r.startsWith("GET ") && !r.contains("/protocol/openid-connect/token")).toList();
        }
    }

    private void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        String query = ex.getRequestURI().getQuery();
        ex.getRequestBody().readAllBytes();
        requests.add(method + " " + path);
        if (path.endsWith("/protocol/openid-connect/token")) {
            reply(ex, 200, "{\"access_token\":\"test-token\"}");
        } else if (path.endsWith("/users") && method.equals("GET")) {
            int first = 0;
            int max = 100;
            if (query != null) {
                for (String p : query.split("&")) {
                    if (p.startsWith("first=")) first = Integer.parseInt(p.substring(6));
                    if (p.startsWith("max=")) max = Integer.parseInt(p.substring(4));
                }
            }
            ArrayNode page = JSON.createArrayNode();
            synchronized (accounts) {
                List<ObjectNode> all = new ArrayList<>(accounts.values());
                for (int i = first; i < Math.min(all.size(), first + max); i++) {
                    page.add(all.get(i));
                }
            }
            reply(ex, 200, page.toString());
        } else if (path.contains("/users/") && method.equals("GET")) {
            ObjectNode n;
            synchronized (accounts) {
                n = accounts.get(path.substring(path.lastIndexOf('/') + 1));
            }
            if (n == null) reply(ex, 404, "{}");
            else reply(ex, 200, n.toString());
        } else {
            reply(ex, 405, "{}");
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
