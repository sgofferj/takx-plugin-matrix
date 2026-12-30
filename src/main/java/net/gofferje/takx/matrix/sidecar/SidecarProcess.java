package net.gofferje.takx.matrix.sidecar;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.invoke.MethodHandles;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** A supervised request/response and event-notification connection to one native Matrix sidecar. */
@SuppressWarnings({"PMD.GuardLogStatement", "PMD.AvoidCatchingGenericException"})
public final class SidecarProcess implements AutoCloseable
{
    private static final Logger LOG = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());
    private static final int MAX_RESPONSE_CHARS = 2 * 1024 * 1024;
    private static final int MAX_REQUEST_BYTES = 60 * 1024;

    private final ObjectMapper mapper;
    private final Process process;
    private final BufferedWriter writer;
    private final Map<Long, CompletableFuture<JsonNode>> pendingRequests = new ConcurrentHashMap<>();
    private final AtomicReference<Consumer<JsonNode>> notificationHandler = new AtomicReference<>();
    private final AtomicReference<Runnable> closeHandler = new AtomicReference<>();
    private final Object requestLock = new Object();
    private final AtomicLong nextId = new AtomicLong();
    private final Thread responseReader;
    private final Thread errorReader;
    private volatile boolean closed;
    private volatile boolean shuttingDown;

    private SidecarProcess(ObjectMapper mapper, Process process) throws IOException
    {
        this.mapper = mapper;
        this.process = process;
        this.writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        this.responseReader = new Thread(this::readResponses, "matrix-sidecar-stdout");
        this.responseReader.setDaemon(true);
        this.responseReader.start();
        this.errorReader = new Thread(this::readErrors, "matrix-sidecar-stderr");
        this.errorReader.setDaemon(true);
        this.errorReader.start();
    }

    public static SidecarProcess start(Path executable, Path dataDirectory, ObjectMapper mapper)
        throws IOException
    {
        Process process = new ProcessBuilder(
            executable.toAbsolutePath().toString(),
            "--data-dir",
            dataDirectory.toAbsolutePath().toString()).start();
        return new SidecarProcess(mapper, process);
    }

    public long pid()
    {
        return process.pid();
    }

    public boolean isAlive()
    {
        return !closed && process.isAlive();
    }

    public void setNotificationHandler(Consumer<JsonNode> handler)
    {
        notificationHandler.set(handler);
    }

    public void setCloseHandler(Runnable handler)
    {
        closeHandler.set(handler);
    }

    public JsonNode request(String method, JsonNode params, Duration timeout)
        throws IOException, SidecarException
    {
        synchronized (requestLock)
        {
            if (closed || !process.isAlive())
            {
                throw new IOException("Matrix sidecar is not running");
            }
            long id = nextId.incrementAndGet();
            ObjectNode request = mapper.createObjectNode();
            request.put("jsonrpc", "2.0");
            request.put("id", id);
            request.put("method", method);
            if (params != null)
            {
                request.set("params", params);
            }

            String encodedRequest = mapper.writeValueAsString(request);
            if (encodedRequest.getBytes(StandardCharsets.UTF_8).length + 1 > MAX_REQUEST_BYTES)
            {
                throw new SidecarException(-32600, "Request is too large");
            }
            CompletableFuture<JsonNode> pending = new CompletableFuture<>();
            pendingRequests.put(id, pending);
            try
            {
                writer.write(encodedRequest);
                writer.newLine();
                writer.flush();

                JsonNode response;
                try
                {
                    response = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                }
                catch (TimeoutException e)
                {
                    throw new IOException("Timed out waiting for Matrix sidecar response", e);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted waiting for Matrix sidecar", e);
                }
                catch (ExecutionException e)
                {
                    Throwable cause = e.getCause();
                    if (cause instanceof IOException io)
                    {
                        throw new IOException(io.getMessage(), e);
                    }
                    throw new IOException("Matrix sidecar request failed", e);
                }

                if (!"2.0".equals(response.path("jsonrpc").asText())
                    || response.path("id").asLong() != id)
                {
                    throw new SidecarException("Invalid JSON-RPC response from Matrix sidecar");
                }
                JsonNode error = response.get("error");
                if (error != null)
                {
                    throw new SidecarException(
                        error.path("code").asInt(), error.path("message").asText("Sidecar error"));
                }
                JsonNode result = response.get("result");
                if (result == null)
                {
                    throw new SidecarException("Matrix sidecar response has no result");
                }
                return result;
            }
            finally
            {
                pendingRequests.remove(id);
            }
        }
    }

    private void readResponses()
    {
        try (BufferedReader reader = new BufferedReader(
            new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)))
        {
            while (true)
            {
                String line = reader.readLine();
                if (line == null)
                {
                    break;
                }
                if (line.length() > MAX_RESPONSE_CHARS)
                {
                    LOG.warn("Matrix sidecar exceeded the protocol response limit; stopping it");
                    process.destroyForcibly();
                    break;
                }
                dispatchLine(line);
            }
        }
        catch (IOException e)
        {
            if (!closed)
            {
                LOG.debug("Matrix sidecar stdout closed: {}", e.toString());
            }
        }
        finally
        {
            failPendingRequests();
            notifyClosed();
        }
    }

    private void dispatchLine(String line)
    {
        final JsonNode message;
        try
        {
            message = mapper.readTree(line);
        }
        catch (IOException e)
        {
            LOG.warn("Matrix sidecar emitted an invalid protocol frame: {}", e.getClass().getSimpleName());
            return;
        }
        if (message == null || !message.isObject())
        {
            LOG.warn("Matrix sidecar emitted a non-object protocol frame");
            return;
        }
        JsonNode method = message.get("method");
        JsonNode id = message.get("id");
        if (method != null && method.isTextual() && (id == null || id.isNull()))
        {
            dispatchNotification(message);
            return;
        }
        if (id == null || !id.isIntegralNumber())
        {
            LOG.debug("Ignoring Matrix sidecar frame without a request id");
            return;
        }
        CompletableFuture<JsonNode> pending = pendingRequests.remove(id.asLong());
        if (pending != null)
        {
            pending.complete(message);
        }
    }

    private void dispatchNotification(JsonNode notification)
    {
        Consumer<JsonNode> handler = notificationHandler.get();
        if (handler == null)
        {
            return;
        }
        try
        {
            handler.accept(notification);
        }
        catch (RuntimeException e)
        {
            LOG.warn("Matrix sidecar notification handler failed: {}", e.getClass().getSimpleName());
        }
    }

    private void failPendingRequests()
    {
        IOException error = new IOException("Matrix sidecar is not running");
        for (Long id : pendingRequests.keySet())
        {
            CompletableFuture<JsonNode> pending = pendingRequests.remove(id);
            if (pending != null)
            {
                pending.completeExceptionally(error);
            }
        }
    }

    private void notifyClosed()
    {
        if (shuttingDown)
        {
            return;
        }
        Runnable handler = closeHandler.get();
        if (handler == null)
        {
            return;
        }
        try
        {
            handler.run();
        }
        catch (RuntimeException e)
        {
            LOG.warn("Matrix sidecar close handler failed: {}", e.getClass().getSimpleName());
        }
    }

    private void readErrors()
    {
        try (BufferedReader reader = new BufferedReader(
            new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8)))
        {
            while (reader.readLine() != null)
            {
                // Deliberately discard content: future SDK diagnostics may contain sensitive data.
            }
        }
        catch (IOException e)
        {
            LOG.debug("Matrix sidecar stderr closed: {}", e.toString());
        }
    }

    @Override
    public void close() throws IOException
    {
        synchronized (requestLock)
        {
            if (closed)
            {
                return;
            }
            shuttingDown = true;
            if (process.isAlive())
            {
                try
                {
                    request("system.shutdown", null, Duration.ofSeconds(2));
                }
                catch (IOException e)
                {
                    LOG.debug("Graceful Matrix sidecar shutdown failed: {}", e.toString());
                }
            }
            closed = true;
        }

        try
        {
            if (!process.waitFor(2, TimeUnit.SECONDS))
            {
                process.destroy();
                if (!process.waitFor(2, TimeUnit.SECONDS))
                {
                    process.destroyForcibly();
                }
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        writer.close();
    }
}
