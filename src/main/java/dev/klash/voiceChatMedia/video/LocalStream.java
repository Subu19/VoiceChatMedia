package dev.klash.voiceChatMedia.video;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;

/**
 * Serves one remote stream to ffmpeg at http://127.0.0.1:port/random-id, fetching it with Java's HTTP client.
 * The downloaded ffmpeg is statically linked, and static glibc crashes when it looks up a host name, so ffmpeg must
 * never see one. Range requests are passed through, so ffmpeg can still seek. Only reachable from this machine.
 */
final class LocalStream implements AutoCloseable {
    private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20)).build();
    private static final List<String> PASSED_BACK = List.of("Content-Type", "Content-Range", "Accept-Ranges");

    private final HttpServer server;
    private final String path = "/" + UUID.randomUUID();

    LocalStream(String upstream) throws IOException {
        URI target = URI.create(upstream);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext(path, exchange -> forward(exchange, target));
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private static void forward(HttpExchange exchange, URI target) throws IOException {
        try (exchange) {
            if (!exchange.getRequestURI().getPath().equals(exchange.getHttpContext().getPath())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            HttpRequest.Builder request = HttpRequest.newBuilder(target).method(exchange.getRequestMethod(), HttpRequest.BodyPublishers.noBody());
            String range = exchange.getRequestHeaders().getFirst("Range");
            if (range != null) request.header("Range", range);
            HttpResponse<InputStream> response;
            try {
                response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                exchange.sendResponseHeaders(502, -1);
                return;
            } catch (IOException e) {
                exchange.sendResponseHeaders(502, -1);
                return;
            }
            for (String header : PASSED_BACK) {
                response.headers().firstValue(header).ifPresent(value -> exchange.getResponseHeaders().set(header, value));
            }
            long length = response.headers().firstValueAsLong("Content-Length").orElse(0);
            boolean head = exchange.getRequestMethod().equalsIgnoreCase("HEAD");
            // 0 = chunked (length unknown), -1 = no body
            exchange.sendResponseHeaders(response.statusCode(), head ? -1 : length > 0 ? length : 0);
            try (InputStream in = response.body(); OutputStream out = exchange.getResponseBody()) {
                if (!head) in.transferTo(out);
            } catch (IOException ignored) {
                // ffmpeg closed the connection (seek, pause, stop) or YouTube dropped it: ffmpeg reconnects
            }
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
