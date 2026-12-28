package net.gofferje.takx.matrix;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Short-lived loopback HTTP listener for the OAuth authorization-code redirect. */
final class OAuthCallbackServer implements AutoCloseable
{
    private static final int MAX_CALLBACK_CHARS = 2048;
    private static final String PAGE = "<!doctype html><html><head><meta charset=\"utf-8\">"
        + "<title>TAKX Matrix</title></head><body style=\"font-family:sans-serif;margin:3rem auto;max-width:32rem\">"
        + "<h2>Matrix sign-in received</h2><p>You can close this browser tab and return to TAKX.</p></body></html>";

    private final HttpServer server;
    private final ExecutorService executor;
    private final String redirectUri;

    private OAuthCallbackServer(HttpServer server, ExecutorService executor, String redirectUri)
    {
        this.server = server;
        this.executor = executor;
        this.redirectUri = redirectUri;
    }

    static OAuthCallbackServer start(Consumer<String> onCallback) throws IOException
    {
        HttpServer server = HttpServer.create(
            new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable ->
        {
            Thread thread = new Thread(runnable, "Matrix-oauth-loopback");
            thread.setDaemon(true);
            return thread;
        });
        int port = server.getAddress().getPort();
        String redirectUri = "http://127.0.0.1:" + port + "/callback";
        server.createContext("/callback", exchange -> handle(exchange, redirectUri, onCallback));
        server.setExecutor(executor);
        server.start();
        return new OAuthCallbackServer(server, executor, redirectUri);
    }

    private static void handle(HttpExchange exchange, String redirectUri, Consumer<String> onCallback)
    {
        int status = 400;
        String response = "Invalid sign-in callback";
        try
        {
            if ("GET".equals(exchange.getRequestMethod()))
            {
                String query = exchange.getRequestURI().getRawQuery();
                String callback = redirectUri + (query == null || query.isEmpty() ? "" : "?" + query);
                if (callback.length() <= MAX_CALLBACK_CHARS)
                {
                    status = 200;
                    response = PAGE;
                    onCallback.accept(callback);
                }
            }
            else
            {
                status = 405;
                response = "Method Not Allowed";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream output = exchange.getResponseBody())
            {
                output.write(bytes);
            }
        }
        catch (IOException | RuntimeException ignored)
        {
            // The browser tab may already be gone; cancellation/timeouts remain available in TAKX.
        }
        finally
        {
            exchange.close();
        }
    }

    String redirectUri()
    {
        return redirectUri;
    }

    @Override
    public void close()
    {
        try
        {
            server.stop(0);
        }
        catch (RuntimeException ignored)
        {
            // Already stopped.
        }
        executor.shutdownNow();
    }
}
