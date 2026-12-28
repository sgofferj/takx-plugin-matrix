package net.gofferje.takx.matrix.model;

import java.net.URI;

/** A configured TAK server mapped to discovered Matrix homeserver and OAuth issuer. */
public record DiscoveredServer(
    String takHost,
    String domain,
    String homeserverUrl,
    String oauthIssuer)
{
    public String homeserverHost()
    {
        return hostOf(homeserverUrl);
    }

    public String oauthHost()
    {
        return hostOf(oauthIssuer);
    }

    public String passwordDefault()
    {
        return homeserverUrl == null || homeserverUrl.isBlank()
            ? (domain == null || domain.isBlank() ? takHost : domain)
            : homeserverUrl;
    }

    public String oauthDefault()
    {
        if (oauthIssuer != null && !oauthIssuer.isBlank())
        {
            return oauthIssuer;
        }
        String base = domain == null || domain.isBlank() ? takHost : domain;
        return "mas." + base;
    }

    public String displayLabel()
    {
        String matrix = homeserverHost();
        String mas = oauthHost();
        String label = (domain == null || domain.isBlank() ? takHost : domain)
            + "  ·  " + (matrix == null ? "no Matrix host" : matrix)
            + (mas == null ? "  ·  no OAuth" : " / " + mas);
        return label;
    }

    private static String hostOf(String url)
    {
        if (url == null || url.isBlank())
        {
            return null;
        }
        try
        {
            String host = URI.create(url).getHost();
            return host == null || host.isBlank() ? null : host;
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    @Override
    public String toString()
    {
        return displayLabel();
    }
}
