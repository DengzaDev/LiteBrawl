package com.litebrawl.web;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** 游戏线程签发，网页线程兑换。一次性消费、限速和清理共用一把锁，锁内不做 I/O。 */
final class LinkCodes {
    private static final long WINDOW = TimeUnit.MINUTES.toMillis(5);
    private static final int MAX_FAILURES = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    private record Code(UUID player, long expires) {
    }

    private record Attempts(long expires, int failures) {
    }

    record Result(UUID player, boolean limited) {
    }

    private final Map<String, Code> codes = new HashMap<>();
    private final Map<UUID, String> latest = new HashMap<>();
    private final Map<String, Attempts> attempts = new HashMap<>();

    synchronized String issue(UUID player, long now) {
        String code;
        do {
            code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        } while (codes.containsKey(code));
        String previous = latest.put(player, code);
        codes.remove(previous);
        codes.put(code, new Code(player, now + WINDOW));
        return code;
    }

    synchronized Result redeem(String remote, String code, long now) {
        Attempts slot = attempts.get(remote);
        if (slot == null || now >= slot.expires) {
            slot = new Attempts(now + WINDOW, 0);
        }
        if (slot.failures >= MAX_FAILURES) {
            return new Result(null, true);
        }
        Code entry = codes.remove(code);
        if (entry != null) {
            latest.remove(entry.player, code);
            if (now < entry.expires) {
                return new Result(entry.player, false);
            }
        }
        attempts.put(remote, new Attempts(slot.expires, slot.failures + 1));
        return new Result(null, false);
    }

    synchronized int purge(long now) {
        attempts.values().removeIf(slot -> now >= slot.expires);
        int before = codes.size();
        codes.entrySet().removeIf(entry -> {
            if (now < entry.getValue().expires) {
                return false;
            }
            latest.remove(entry.getValue().player, entry.getKey());
            return true;
        });
        return before - codes.size();
    }
}
