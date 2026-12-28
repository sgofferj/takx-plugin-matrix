package net.gofferje.takx.matrix;

import gov.tak.api.comms.takserver.ITakServerConnection;
import gov.tak.api.comms.takserver.ITakServerConnectionManager;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Derives login defaults from configured TAK servers, with no hard-coded deployment. */
@SuppressWarnings({"PMD.AvoidCatchingGenericException", "PMD.CognitiveComplexity", "PMD.GodClass"})
public final class TakServerDefaults
{
    private static final Set<String> SERVICE_LABELS = Set.of(
        "tak", "mtls", "tls", "ssl", "takserver", "gateway", "api", "server", "od", "edge");
    private static final int MIN_LABELS = 2;
    private static final int MAX_LABELS = 253;
    private static final int MAX_LABEL_LENGTH = 63;

    private TakServerDefaults()
    {
    }

    /**
     * Domain derived from the first configured TAK server. A leading {@code tak.} label is
     * stripped so {@code tak.example.org} yields {@code example.org}, as ODMatrix does. A host
     * without that prefix is used as-is when it is already a valid DNS domain.
     */
    public static String domainFromConnections(ITakServerConnectionManager manager)
    {
        if (manager == null)
        {
            return null;
        }
        try
        {
            return firstDomain(manager.getTakServerConnections());
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    public static String firstDomain(Collection<? extends ITakServerConnection> connections)
    {
        if (connections == null)
        {
            return null;
        }
        for (String host : hosts(connections))
        {
            String domain = domainFromHost(host);
            if (domain != null)
            {
                return domain;
            }
        }
        return null;
    }

    public static List<String> configuredHosts(ITakServerConnectionManager manager)
    {
        if (manager == null)
        {
            return List.of();
        }
        try
        {
            return hosts(manager.getTakServerConnections());
        }
        catch (RuntimeException e)
        {
            return List.of();
        }
    }

    private static List<String> hosts(Collection<? extends ITakServerConnection> connections)
    {
        if (connections == null)
        {
            return List.of();
        }
        Set<String> hosts = new LinkedHashSet<>();
        for (ITakServerConnection connection : connections)
        {
            if (connection == null)
            {
                continue;
            }
            URI uri = connection.getUri();
            if (uri == null && connection.getConnectionConfig() != null)
            {
                uri = connection.getConnectionConfig().getUri();
            }
            if (uri == null || uri.getHost() == null)
            {
                continue;
            }
            String host = uri.getHost().trim().toLowerCase(Locale.ROOT);
            if (domainFromHost(host) != null)
            {
                hosts.add(host);
            }
        }
        return new ArrayList<>(hosts);
    }

    public static String domainFromHost(String host)
    {
        if (host == null)
        {
            return null;
        }
        String value = host.trim().toLowerCase(Locale.ROOT);
        if (value.endsWith("."))
        {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty() || value.length() > MAX_LABELS
            || value.indexOf(':') >= 0 || value.indexOf('[') >= 0
            || value.chars().anyMatch(Character::isISOControl))
        {
            return null;
        }
        String[] labels = value.split("\\.", -1);
        if (labels.length < MIN_LABELS)
        {
            return null;
        }
        for (String label : labels)
        {
            if (label.isEmpty() || label.length() > MAX_LABEL_LENGTH
                || label.startsWith("-") || label.endsWith("-")
                || !label.chars().allMatch(c -> (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-'))
            {
                return null;
            }
        }
        if (labels[labels.length - 1].chars().allMatch(c -> c >= '0' && c <= '9'))
        {
            return null;
        }
        int start = 0;
        while (labels.length - start > 2 && SERVICE_LABELS.contains(labels[start]))
        {
            start++;
        }
        if (start == 0)
        {
            return value;
        }
        StringBuilder stripped = new StringBuilder();
        for (int index = start; index < labels.length; index++)
        {
            if (stripped.length() > 0)
            {
                stripped.append('.');
            }
            stripped.append(labels[index]);
        }
        return stripped.toString();
    }

    public static String connectDefault(String domain)
    {
        return domain == null || domain.isBlank() ? null : domain;
    }

    public static String oauthDefault(String domain)
    {
        return domain == null || domain.isBlank() ? null : "mas." + domain;
    }
}
