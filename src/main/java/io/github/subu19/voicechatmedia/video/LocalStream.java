package io.github.subu19.voicechatmedia.video;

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
 * never see one. Range requests are passed through, so ffmpeg can still seek. HLS playlists (Twitch) are rewritten
 * so every playlist and segment they name is fetched through here too, at /random-id/u/&lt;encoded link&gt;. Only reachable
 * from this machine.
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
        server.createContext(path, exchange -> forward(exchange, target, path));
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private static void forward(HttpExchange exchange, URI main, String base) throws IOException {
        try (exchange) {
            String requested = exchange.getRequestURI().getRawPath();
            URI target = requested.equals(base) ? main : linked(requested, base);
            if (target == null) {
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
            String type = response.headers().firstValue("Content-Type").orElse("").toLowerCase(java.util.Locale.ROOT);
            if (response.statusCode() == 200 && (type.contains("mpegurl") || response.uri().getPath().endsWith(".m3u8"))) {
                String local = "http://127.0.0.1:" + exchange.getLocalAddress().getPort() + base;
                byte[] body;
                try (InputStream in = response.body()) {
                    body = rewrite(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), response.uri(), local)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                }
                exchange.sendResponseHeaders(200, body.length == 0 ? -1 : body.length);
                if (body.length > 0) exchange.getResponseBody().write(body);
                return;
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

    /** The upstream link of a /base/u/&lt;base64url&gt; path, or null. */
    private static URI linked(String requested, String base) {
        String prefix = base + "/u/";
        if (!requested.startsWith(prefix)) return null;
        String encoded = requested.substring(prefix.length());
        int dot = encoded.indexOf('.'); // the original extension, kept for ffmpeg (base64url has no dots)
        if (dot >= 0) encoded = encoded.substring(0, dot);
        try {
            URI uri = URI.create(new String(java.util.Base64.getUrlDecoder().decode(encoded),
                    java.nio.charset.StandardCharsets.UTF_8));
            return "https".equals(uri.getScheme()) || "http".equals(uri.getScheme()) ? uri : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static final java.util.regex.Pattern URI_ATTRIBUTE = java.util.regex.Pattern.compile("URI=\"([^\"]+)\"");

    /** Points every link in an HLS playlist (lines, and URI="..." in tags) at this proxy. */
    static String rewrite(String playlist, URI from, String local) {
        StringBuilder out = new StringBuilder();
        for (String line : playlist.split("\r?\n", -1)) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                out.append(line);
            } else if (trimmed.startsWith("#")) {
                out.append(URI_ATTRIBUTE.matcher(line).replaceAll(m ->
                        java.util.regex.Matcher.quoteReplacement("URI=\"" + local(from, m.group(1), local) + "\"")));
            } else {
                out.append(local(from, trimmed, local));
            }
            out.append('\n');
        }
        return out.toString();
    }

    private static String local(URI from, String link, String local) {
        URI absolute = from.resolve(link.strip());
        String path = absolute.getPath() == null ? "" : absolute.getPath();
        String name = path.substring(path.lastIndexOf('/') + 1);
        String extension = name.matches(".*\\.[A-Za-z0-9]{1,5}") ? name.substring(name.lastIndexOf('.')) : "";
        return local + "/u/" + java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(absolute.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)) + extension;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
