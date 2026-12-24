package cn.oleda.find;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.BiPredicate;

/**
 * Tracks the short window in which a relay request may produce a delayed TPA invite.
 * The API response can arrive after the invite, so messages seen while the request is
 * in flight are retained until the selected bot username is known.
 */
final class RelayAcceptGate {
    private long generation;
    private long pendingUntil;
    private long armedUntil;
    private List<String> botNames = List.of();
    private final List<String> pendingMessages = new ArrayList<>();

    long begin(long now, long windowMs) {
        generation++;
        pendingUntil = now + Math.max(1_000L, windowMs);
        armedUntil = 0L;
        botNames = List.of();
        pendingMessages.clear();
        return generation;
    }

    boolean arm(long token, long now, String username, long windowMs) {
        return armAny(token, now,
                username == null ? List.of() : List.of(username), windowMs);
    }

    boolean armAny(long token, long now, Collection<String> botUsernames, long windowMs) {
        if (token != generation || now >= pendingUntil || botUsernames == null) {
            return false;
        }
        List<String> names = botUsernames.stream()
                .filter(name -> name != null && !name.isBlank())
                .distinct()
                .toList();
        if (names.isEmpty()) return false;
        botNames = names;
        pendingUntil = 0L;
        armedUntil = now + Math.max(1_000L, windowMs);
        return true;
    }

    boolean isArmed(long now) {
        return now < armedUntil && !botNames.isEmpty();
    }

    List<String> botNames() {
        return List.copyOf(botNames);
    }

    boolean isWaiting(long now) {
        return pendingUntil > now;
    }

    boolean buffer(long now, String message) {
        if (message == null || now >= pendingUntil) {
            if (now >= pendingUntil) pendingMessages.clear();
            return false;
        }
        if (pendingMessages.size() == 8) pendingMessages.remove(0);
        pendingMessages.add(message);
        return true;
    }

    List<String> drainPending(long now, BiPredicate<String, String> matcher) {
        if (!isArmed(now)) {
            pendingMessages.clear();
            return List.of();
        }
        List<String> matches = new ArrayList<>();
        for (String message : pendingMessages) {
            for (String botName : botNames) {
                if (matcher.test(message, botName)) {
                    matches.add(message);
                    break;
                }
            }
        }
        pendingMessages.clear();
        return matches;
    }

    void consume() {
        armedUntil = 0L;
        pendingUntil = 0L;
        botNames = List.of();
        pendingMessages.clear();
    }

    void clear() {
        generation++;
        consume();
    }
}
