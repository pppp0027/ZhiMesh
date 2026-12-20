package com.pppp.zhimesh;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

final class StreamingModelStub implements AutoCloseable {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpServer server;
    private final ExecutorService workers = Executors.newFixedThreadPool(6);
    final Map<String, String> requests = new ConcurrentHashMap<>();
    int delayMillis;
    private final CountDownLatch release = new CountDownLatch(1);
    private volatile String requestBody;
    volatile boolean fail;
    volatile boolean probeDisconnect;
    volatile boolean disconnected;
    final AtomicInteger calls = new AtomicInteger();

    StreamingModelStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", this::stream);
        server.setExecutor(workers);
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    void finish() {
        release.countDown();
    }

    String requestBody() {
        return requestBody;
    }

    private void stream(HttpExchange exchange) throws IOException {
        try (exchange) {
            byte[] request = exchange.getRequestBody().readAllBytes();
            calls.incrementAndGet();
            if (!JSON.readTree(request).path("stream").asBoolean()) {
                byte[] response = """
                        {"model":"local-test","choices":[{"index":0,"message":{"role":"assistant","content":"[]"},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":2,"total_tokens":12}}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
                return;
            }
            requestBody = new String(request, StandardCharsets.UTF_8);
            String traceId = exchange.getRequestHeaders().getFirst("X-Trace-Id");
            if (traceId != null) {
                requests.put(traceId, new String(request, StandardCharsets.UTF_8));
            }
            TimeUnit.MILLISECONDS.sleep(delayMillis);
            if (fail) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            OutputStream output = exchange.getResponseBody();
            send(output, """
                    {"id":"chatcmpl-test","model":"local-test","choices":[{"index":0,"delta":{"role":"assistant","content":"first"}}]}""");
            if (!release.await(15, TimeUnit.SECONDS)) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(delayMillis);
            if (probeDisconnect) {
                String chunk = """
                        {"id":"chatcmpl-test","model":"local-test","choices":[{"index":0,"delta":{"content":"%s"}}]}""".formatted("x".repeat(4096));
                try {
                    for (int attempt = 0; attempt < 500; attempt++) {
                        send(output, chunk);
                        TimeUnit.MILLISECONDS.sleep(10);
                    }
                } catch (IOException closed) {
                    disconnected = true;
                }
                return;
            }
            send(output, """
                    {"id":"chatcmpl-test","model":"local-test","choices":[{"index":0,"delta":{"content":"second"}}]}""");
            send(output, """
                    {"id":"chatcmpl-test","model":"local-test","choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":12,"completion_tokens":2,"total_tokens":14}}""");
            send(output, "[DONE]");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void send(OutputStream output, String data) throws IOException {
        output.write(("data: " + data + "\n\n").getBytes(StandardCharsets.UTF_8));
        output.flush();
    }

    @Override
    public void close() {
        finish();
        server.stop(0);
        workers.shutdownNow();
    }
}
