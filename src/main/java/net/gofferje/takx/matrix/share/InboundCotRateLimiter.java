package net.gofferje.takx.matrix.share;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/** Sliding one-minute per-sender limit for inbound Matrix map items. */
final class InboundCotRateLimiter
{
    private static final long WINDOW_MS = 60_000L;
    private final int perMinute;
    private final Map<String, Deque<Long>> recent = new HashMap<>();

    InboundCotRateLimiter(int perMinute)
    {
        this.perMinute = perMinute;
    }

    synchronized boolean allow(String sender, long now)
    {
        Deque<Long> times = recent.computeIfAbsent(sender, ignored -> new ArrayDeque<>());
        while (!times.isEmpty() && now - times.peekFirst() >= WINDOW_MS)
        {
            times.removeFirst();
        }
        if (times.size() >= perMinute)
        {
            return false;
        }
        times.addLast(now);
        return true;
    }
}
