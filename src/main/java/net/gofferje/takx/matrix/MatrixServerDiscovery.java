package net.gofferje.takx.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.gofferje.takx.matrix.model.DiscoveredServer;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/** Probes configured TAK-server domains for Matrix homeserver and MAS/OAuth metadata. */
public final class MatrixServerDiscovery
{
    interface Fetcher
    {
        String fetch(String url);
    }

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(3);
    private static final int MAX_RESPONSE_CHARS = 128 * 1024;

    private MatrixServerDiscovery()
    {
    }

    public static List<DiscoveredServer> discover(List<String> takHosts, ObjectMapper mapper)
    {
        return discover(takHosts, mapper, new HttpClientFetcher());
    }

    static List<DiscoveredServer> discover(List<String> takHosts, ObjectMapper mapper, Fetcher fetcher)
    {
        List<DiscoveredServer> result = new ArrayList<>();
        if (takHosts == null)
        {
            return result;
        }
        Set<String> seenHosts = new LinkedHashSet<>();
        Set<String> seenHomeservers = new LinkedHashSet<>();
        for (String rawHost : takHosts)
        {
            String host = normalizeHost(rawHost);
            if (host == null || !seenHosts.add(host))
            {
                continue;
            }
            String domain = TakServerDefaults.domainFromHost(host);
            if (domain == null)
            {
                domain = host;
            }
            DiscoveredServer discovered = probeHost(host, domain, mapper, fetcher);
            if (seenHomeservers.add(discovered.homeserverUrl() + "|" + discovered.takHost()))
            {
                result.add(discovered);
            }
        }
        return result;
    }

    public static void discoverAsync(
        List<String> takHosts,
        ObjectMapper mapper,
        Consumer<List<DiscoveredServer>> callback)
    {
        Thread thread = new Thread(() ->
        {
            List<DiscoveredServer> servers;
            try
            {
                servers = discover(takHosts, mapper);
            }
            catch (RuntimeException e)
            {
                servers = List.of();
            }
            if (callback != null)
            {
                callback.accept(servers);
            }
        }, "Matrix-server-discovery");
        thread.setDaemon(true);
        thread.start();
    }

    static List<String> candidateBaseUrls(String host, String domain)
    {
        Set<String> candidates = new LinkedHashSet<>();
        if (domain != null && !domain.isBlank())
        {
            candidates.add("https://" + domain);
            candidates.add("https://matrix." + domain);
            candidates.add("https://synapse." + domain);
            candidates.add("https://www." + domain);
            candidates.add("https://chat." + domain);
        }
        if (host != null && !host.isBlank())
        {
            candidates.add("https://" + host);
        }
        return new ArrayList<>(candidates);
    }

    private static DiscoveredServer probeHost(
        String host,
        String domain,
        ObjectMapper mapper,
        Fetcher fetcher)
    {
        for (String baseUrl : candidateBaseUrls(host, domain))
        {
            String body = fetcher.fetch(baseUrl + "/.well-known/matrix/client");
            if (body == null || body.isBlank() || body.length() > MAX_RESPONSE_CHARS)
            {
                continue;
            }
            try
            {
                JsonNode root = mapper.readTree(body);
                String homeserver = validateHttpsUrl(
                    root.path("m.homeserver").path("base_url").asText(""));
                if (homeserver == null)
                {
                    continue;
                }
                String issuer = extractIssuer(root);
                if (issuer == null)
                {
                    issuer = probeAuthMetadata(homeserver, mapper, fetcher);
                }
                if (issuer == null)
                {
                    issuer = probeIssuerByName(domain, mapper, fetcher);
                }
                return new DiscoveredServer(host, domain, homeserver, issuer);
            }
            catch (IOException | RuntimeException ignored)
            {
                // Try the next candidate address.
            }
        }
        return new DiscoveredServer(host, domain, "https://" + domain + "/", null);
    }

    private static String probeAuthMetadata(String homeserver, ObjectMapper mapper, Fetcher fetcher)
    {
        String base = homeserver.endsWith("/") ? homeserver : homeserver + "/";
        String body = fetcher.fetch(base + "_matrix/client/v1/auth_metadata");
        if (body == null || body.isBlank() || body.length() > MAX_RESPONSE_CHARS)
        {
            return null;
        }
        try
        {
            JsonNode root = mapper.readTree(body);
            if (root.has("authorization_endpoint") || root.has("token_endpoint"))
            {
                return extractIssuer(root);
            }
        }
        catch (IOException | RuntimeException ignored)
        {
            // Invalid metadata is ignored.
        }
        return null;
    }

    private static String probeIssuerByName(String domain, ObjectMapper mapper, Fetcher fetcher)
    {
        if (domain == null || domain.isBlank())
        {
            return null;
        }
        for (String prefix : List.of("mas.", "sso.", "auth."))
        {
            String base = "https://" + prefix + domain;
            String body = fetcher.fetch(base + "/.well-known/openid-configuration");
            if (body == null || body.isBlank() || body.length() > MAX_RESPONSE_CHARS)
            {
                continue;
            }
            try
            {
                JsonNode root = mapper.readTree(body);
                if (!root.has("authorization_endpoint") || !root.has("token_endpoint"))
                {
                    continue;
                }
                String issuer = validateHttpsUrl(root.path("issuer").asText(""));
                if (issuer != null)
                {
                    return issuer;
                }
            }
            catch (IOException | RuntimeException ignored)
            {
                // Not an OAuth metadata document.
            }
        }
        return null;
    }

    private static String extractIssuer(JsonNode root)
    {
        String issuer = validateHttpsUrl(
            root.path("m.authentication").path("issuer").asText(""));
        if (issuer == null)
        {
            issuer = validateHttpsUrl(
                root.path("org.matrix.msc2965.authentication").path("issuer").asText(""));
        }
        if (issuer == null)
        {
            issuer = validateHttpsUrl(root.path("issuer").asText(""));
        }
        return issuer;
    }

    static String validateHttpsUrl(String value)
    {
        if (value == null)
        {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || trimmed.length() > 512
            || trimmed.chars().anyMatch(c -> Character.isISOControl(c) || Character.isWhitespace(c)))
        {
            return null;
        }
        try
        {
            URI uri = URI.create(trimmed);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                || uri.getHost() == null || uri.getHost().isBlank()
                || uri.getUserInfo() != null || uri.getFragment() != null)
            {
                return null;
            }
            return trimmed;
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    private static String normalizeHost(String value)
    {
        if (value == null)
        {
            return null;
        }
        String host = value.trim().toLowerCase(Locale.ROOT);
        if (host.endsWith("."))
        {
            host = host.substring(0, host.length() - 1);
        }
        if (host.isEmpty() || host.length() > 253
            || host.contains("/") || host.contains(":") || host.contains("[")
            || host.chars().anyMatch(Character::isISOControl))
        {
            return null;
        }
        return TakServerDefaults.domainFromHost(host) == null ? null : host;
    }

    private static final class HttpClientFetcher implements Fetcher
    {
        private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

        @Override
        public String fetch(String url)
        {
            try
            {
                HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Accept", "application/json")
                    .header("User-Agent", "TAKX-Matrix/0.1")
                    .GET()
                    .build();
                HttpResponse<byte[]> response = client.send(
                    request, HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() != 200)
                {
                    return null;
                }
                byte[] body = response.body();
                if (body == null || body.length == 0 || body.length > MAX_RESPONSE_CHARS * 4)
                {
                    return null;
                }
                String text = new String(body, StandardCharsets.UTF_8);
                return text.length() > MAX_RESPONSE_CHARS ? null : text;
            }
            catch (IOException e)
            {
                return null;
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return null;
            }
            catch (RuntimeException e)
            {
                return null;
            }
        }
    }
}
