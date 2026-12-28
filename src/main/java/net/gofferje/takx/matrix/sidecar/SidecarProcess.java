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
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** A supervised request/response connection to one native Matrix sidecar process. */
@SuppressWarnings("PMD.GuardLogStatement")
public final class SidecarProcess implements AutoCloseable
{
    private static final Logger LOG = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());
    private static final int MAX_RESPONSE_CHARS = 2 * 1024 * 1024;
    private static final int MAX_REQUEST_BYTES = 60 * 1024;

    private final ObjectMapper mapper;
    private final Process process;
    private final BufferedWriter writer;
    private final BlockingQueue<String> responses = new ArrayBlockingQueue<>(16);
    private final Object requestLock = new Object();
    private final AtomicLong nextId = new AtomicLong();
    private final Thread responseReader;
    private final Thread errorReader;
    private volatile boolean closed;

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
            responses.clear();
            writer.write(encodedRequest);
            writer.newLine();
            writer.flush();

            final String line;
            try
            {
                line = responses.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted waiting for Matrix sidecar", e);
            }
            if (line == null)
            {
                throw new IOException("Timed out waiting for Matrix sidecar response");
            }

            JsonNode response = mapper.readTree(line);
            if (!"2.0".equals(response.path("jsonrpc").asText()) || response.path("id").asLong() != id)
            {
                throw new SidecarException("Invalid JSON-RPC response from Matrix sidecar");
            }
            JsonNode error = response.get("error");
            if (error != null)
            {
                throw new SidecarException(error.path("code").asInt(), error.path("message").asText("Sidecar error"));
            }
            JsonNode result = response.get("result");
            if (result == null)
            {
                throw new SidecarException("Matrix sidecar response has no result");
            }
            return result;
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
                    return;
                }
                responses.put(line);
            }
        }
        catch (IOException e)
        {
            if (!closed)
            {
                LOG.debug("Matrix sidecar stdout closed: {}", e.toString());
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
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
