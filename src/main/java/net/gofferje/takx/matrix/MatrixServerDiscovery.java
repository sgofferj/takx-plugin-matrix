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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Probes configured TAK-server hosts and their deployment domains for Matrix homeserver and MAS/OIDC
 * metadata. OD deployments commonly split services across subdomains such as
 * {@code tak.heroic-haddock.test.pvarki.fi}, {@code mtls.heroic-haddock.test.pvarki.fi},
 * {@code matrix....} and {@code mas....}; discovery strips service labels, walks parent deployment
 * domains, and checks well-known, direct homeserver and OIDC endpoints in parallel.
 */
@SuppressWarnings({
    "PMD.AvoidCatchingGenericException",
    "PMD.AvoidDeeplyNestedIfStmts",
    "PMD.AvoidInstantiatingObjectsInLoops",
    "PMD.CognitiveComplexity",
    "PMD.GodClass"
})
public final class MatrixServerDiscovery
{
    @FunctionalInterface
    interface Fetcher
    {
        String fetch(String url);

        default Map<String, String> fetchAll(List<String> urls)
        {
            Map<String, String> responses = new LinkedHashMap<>();
            for (String url : urls)
            {
                String body = fetch(url);
                if (body != null)
                {
                    responses.put(url, body);
                }
            }
            return responses;
        }
    }

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(3);
    private static final int MAX_RESPONSE_CHARS = 128 * 1024;
    private static final int MIN_PARENT_LABELS = 3;
    private static final int HTTP_OK = 200;
    private static final String HTTPS_PREFIX = "https://";
    private static final String ISSUER_KEY = "issuer";
    private static final List<String> HOMESERVER_PREFIXES = List.of(
        "", "matrix.", "synapse.", "chat.", "homeserver.", "im.", "element.");
    private static final List<String> ISSUER_PREFIXES = List.of(
        "mas.", "auth.", "sso.", "id.", "oidc.", "login.");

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
        List<String> candidates = new ArrayList<>();
        for (String base : baseHosts(host, domain))
        {
            for (String prefix : HOMESERVER_PREFIXES)
            {
                String candidate = HTTPS_PREFIX + prefix + base;
                if (!candidates.contains(candidate))
                {
                    candidates.add(candidate);
                }
            }
        }
        return candidates;
    }

    static List<String> baseHosts(String host, String domain)
    {
        Set<String> bases = new LinkedHashSet<>();
        String normalizedHost = host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
        String stripped = domain == null ? normalizedHost : domain.trim().toLowerCase(Locale.ROOT);
        if (TakServerDefaults.domainFromHost(stripped) != null)
        {
            bases.add(stripped);
        }
        if (!normalizedHost.isEmpty() && !normalizedHost.equals(stripped)
            && TakServerDefaults.domainFromHost(normalizedHost) != null)
        {
            bases.add(normalizedHost);
        }
        if (!stripped.isEmpty())
        {
            String[] labels = stripped.split("\\.");
            for (int index = 1; index < labels.length; index++)
            {
                if (labels.length - index < MIN_PARENT_LABELS)
                {
                    break;
                }
                String parent = String.join(".", List.of(labels).subList(index, labels.length));
                if (TakServerDefaults.domainFromHost(parent) != null)
                {
                    bases.add(parent);
                }
            }
        }
        return new ArrayList<>(bases);
    }

    private static DiscoveredServer probeHost(
        String host,
        String domain,
        ObjectMapper mapper,
        Fetcher fetcher)
    {
        List<String> baseUrls = candidateBaseUrls(host, domain);
        List<String> urls = new ArrayList<>();
        for (String baseUrl : baseUrls)
        {
            urls.add(baseUrl + "/.well-known/matrix/client");
            urls.add(baseUrl + "/_matrix/client/versions");
        }
        Map<String, String> responses = fetcher.fetchAll(urls);
        ProbeResult probe = findHomeserver(baseUrls, responses, mapper);
        if (probe == null)
        {
            return new DiscoveredServer(host, domain, HTTPS_PREFIX + domain + "/", null);
        }
        String issuer = probe.issuer;
        if (issuer == null)
        {
            issuer = probeAuthMetadata(probe.homeserver, mapper, fetcher);
        }
        if (issuer == null)
        {
            issuer = probeIssuerCandidates(probe.homeserver, domain, mapper, fetcher);
        }
        return new DiscoveredServer(host, domain, probe.homeserver, issuer);
    }

    private static ProbeResult findHomeserver(
        List<String> baseUrls,
        Map<String, String> responses,
        ObjectMapper mapper)
    {
        for (String baseUrl : baseUrls)
        {
            String body = responses.get(baseUrl + "/.well-known/matrix/client");
            if (body == null || body.isBlank() || body.length() > MAX_RESPONSE_CHARS)
            {
                continue;
            }
            try
            {
                JsonNode root = mapper.readTree(body);
                String homeserver = validateHttpsUrl(
                    root.path("m.homeserver").path("base_url").asText(""));
                if (homeserver != null)
                {
                    return new ProbeResult(homeserver, extractIssuer(root));
                }
            }
            catch (IOException | RuntimeException ignored)
            {
                // Try the next address.
            }
        }
        for (String baseUrl : baseUrls)
        {
            String body = responses.get(baseUrl + "/_matrix/client/versions");
            if (body == null || body.isBlank() || body.length() > MAX_RESPONSE_CHARS)
            {
                continue;
            }
            try
            {
                JsonNode root = mapper.readTree(body);
                JsonNode versions = root.path("versions");
                if (versions.isArray() && !versions.isEmpty())
                {
                    String homeserver = validateHttpsUrl(baseUrl + "/");
                    if (homeserver != null)
                    {
                        String issuer = extractIssuer(root);
                        if (issuer == null)
                        {
                            String wellKnown = responses.get(baseUrl + "/.well-known/matrix/client");
                            if (wellKnown != null && wellKnown.length() <= MAX_RESPONSE_CHARS)
                            {
                                issuer = extractIssuer(mapper.readTree(wellKnown));
                            }
                        }
                        return new ProbeResult(homeserver, issuer);
                    }
                }
            }
            catch (IOException | RuntimeException ignored)
            {
                // Not a Matrix homeserver.
            }
        }
        return null;
    }

    private static String probeAuthMetadata(String homeserver, ObjectMapper mapper, Fetcher fetcher)
    {
        String base = homeserver.endsWith("/") ? homeserver : homeserver + "/";
        List<String> urls = List.of(
            base + "_matrix/client/v1/auth_metadata",
            base + "_matrix/client/unstable/org.matrix.msc2965/auth_metadata",
            base + "_matrix/client/unstable/org.matrix.msc2965/auth_issuer",
            base + ".well-known/openid-configuration");
        Map<String, String> responses = fetcher.fetchAll(urls);
        for (String url : urls)
        {
            String body = responses.get(url);
            if (body == null || body.isBlank() || body.length() > MAX_RESPONSE_CHARS)
            {
                continue;
            }
            try
            {
                JsonNode root = mapper.readTree(body);
                if (root.has("authorization_endpoint") || root.has("token_endpoint"))
                {
                    String issuer = extractIssuer(root);
                    if (issuer != null)
                    {
                        return issuer;
                    }
                }
                else if (url.endsWith("/auth_issuer"))
                {
                    String issuer = validateHttpsUrl(root.path(ISSUER_KEY).asText(""));
                    if (issuer != null)
                    {
                        return issuer;
                    }
                }
            }
            catch (IOException | RuntimeException ignored)
            {
                // Invalid metadata is ignored; try the next endpoint.
            }
        }
        return null;
    }

    private static String probeIssuerCandidates(
        String homeserver,
        String domain,
        ObjectMapper mapper,
        Fetcher fetcher)
    {
        Set<String> domains = new LinkedHashSet<>();
        if (domain != null && !domain.isBlank())
        {
            domains.add(domain);
        }
        for (String base : baseHosts(domain, domain))
        {
            domains.add(base);
        }
        try
        {
            URI uri = URI.create(homeserver);
            if (uri.getHost() != null)
            {
                domains.add(uri.getHost().toLowerCase(Locale.ROOT));
                String hsDomain = TakServerDefaults.domainFromHost(uri.getHost());
                if (hsDomain != null)
                {
                    domains.add(hsDomain);
                }
            }
        }
        catch (IllegalArgumentException ignored)
        {
            // Use the already collected domains.
        }
        List<String> urls = new ArrayList<>();
        for (String candidateDomain : domains)
        {
            if (candidateDomain == null || candidateDomain.isBlank())
            {
                continue;
            }
            for (String prefix : ISSUER_PREFIXES)
            {
                String base = HTTPS_PREFIX + prefix + candidateDomain;
                urls.add(base + "/.well-known/openid-configuration");
                urls.add(base + "/.well-known/oauth-authorization-server");
            }
            String direct = HTTPS_PREFIX + candidateDomain;
            urls.add(direct + "/.well-known/openid-configuration");
            urls.add(direct + "/.well-known/oauth-authorization-server");
        }
        Map<String, String> responses = fetcher.fetchAll(urls);
        for (String url : urls)
        {
            String body = responses.get(url);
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
            root.path("m.authentication").path(ISSUER_KEY).asText(""));
        if (issuer == null)
        {
            issuer = validateHttpsUrl(
                root.path("org.matrix.msc2965.authentication").path(ISSUER_KEY).asText(""));
        }
        if (issuer == null)
        {
            issuer = validateHttpsUrl(root.path(ISSUER_KEY).asText(""));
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

    private record ProbeResult(String homeserver, String issuer)
    {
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
            return fetchAll(List.of(url)).get(url);
        }

        @Override
        public Map<String, String> fetchAll(List<String> urls)
        {
            Map<String, String> results = new LinkedHashMap<>();
            Map<String, CompletableFuture<HttpResponse<byte[]>>> pending = new LinkedHashMap<>();
            for (String url : urls)
            {
                try
                {
                    HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                        .timeout(REQUEST_TIMEOUT)
                        .header("Accept", "application/json")
                        .header("User-Agent", "TAKX-Matrix/0.1")
                        .GET()
                        .build();
                    pending.put(url, client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()));
                }
                catch (RuntimeException ignored)
                {
                    // Skip malformed candidate URL.
                }
            }
            for (Map.Entry<String, CompletableFuture<HttpResponse<byte[]>>> entry : pending.entrySet())
            {
                try
                {
                    HttpResponse<byte[]> response = entry.getValue().join();
                    if (response.statusCode() != HTTP_OK)
                    {
                        continue;
                    }
                    byte[] body = response.body();
                    if (body == null || body.length == 0 || body.length > MAX_RESPONSE_CHARS * 4)
                    {
                        continue;
                    }
                    String text = new String(body, StandardCharsets.UTF_8);
                    if (text.length() <= MAX_RESPONSE_CHARS)
                    {
                        results.put(entry.getKey(), text);
                    }
                }
                catch (RuntimeException ignored)
                {
                    // Timeout, DNS failure or invalid response.
                }
            }
            return results;
        }
    }
}
