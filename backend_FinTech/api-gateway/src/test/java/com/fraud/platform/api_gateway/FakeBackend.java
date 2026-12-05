package com.fraud.platform.api_gateway;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

final class FakeBackend {

    private final HttpServer server;
    private final List<Map<String, String>> requests = new CopyOnWriteArrayList<>();

    FakeBackend() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", exchange -> {
            Map<String, String> seen = new HashMap<>();
            exchange.getRequestHeaders().forEach((name, values) ->
                    seen.put(name.toLowerCase(Locale.ROOT), String.join(",", values)));
            seen.put(":path", exchange.getRequestURI().getRawPath());
            requests.add(seen);

            if (exchange.getRequestURI().getPath().endsWith("/slow")) {
                try {
                    Thread.sleep(3_000);   // plus long que le délai de réponse de la Gateway en test
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            try {
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            } catch (IOException ignored) {
                // la Gateway a pu couper la connexion (test de délai) : sans importance
            }
        });
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.start();
    }

    String url() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
    int requestCount() { return requests.size(); }
    Map<String, String> lastRequest() { return requests.get(requests.size() - 1); }
    void reset() { requests.clear(); }
}