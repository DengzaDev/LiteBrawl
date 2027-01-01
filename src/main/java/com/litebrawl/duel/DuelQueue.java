package com.litebrawl.duel;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 按入队顺序匹配。匹配时使用当前分数快照，查玩家、发消息、建房均在锁外完成。 */
final class DuelQueue {
    record Ticket(UUID player, long joinedAt, boolean casual) {
        long seconds(long now) {
            return Math.max(0L, now - joinedAt) / 1000L;
        }

        boolean expired(long now, int timeoutSeconds) {
            return timeoutSeconds > 0 && seconds(now) >= timeoutSeconds;
        }
    }

    record Pair(Ticket first, Ticket second) {
    }

    private final Map<UUID, Ticket> tickets = new LinkedHashMap<>();

    synchronized boolean add(UUID id, long now, boolean casual) {
        return tickets.putIfAbsent(id, new Ticket(id, now, casual)) == null;
    }

    synchronized Ticket get(UUID id) {
        return tickets.get(id);
    }

    synchronized boolean remove(UUID id) {
        return tickets.remove(id) != null;
    }

    synchronized boolean discard(Ticket ticket) {
        return tickets.get(ticket.player) == ticket && remove(ticket.player);
    }

    synchronized List<Ticket> snapshot() {
        return List.copyOf(tickets.values());
    }

    synchronized int size() {
        return tickets.size();
    }

    synchronized void clear() {
        tickets.clear();
    }

    /** 先找等得最久且能配对的人，再选分差最小者。分差相同时保留先入队的人。 */
    static Pair find(List<Ticket> waiting, Map<UUID, Integer> ratings, long now) {
        for (int i = 0; i < waiting.size() - 1; i++) {
            Ticket first = waiting.get(i);
            Integer rating = ratings.get(first.player);
            if (rating == null) {
                continue;
            }
            int window = DuelService.queueEloWindow(first.seconds(now));
            Ticket best = null;
            long distance = Long.MAX_VALUE;
            for (int j = i + 1; j < waiting.size(); j++) {
                Ticket second = waiting.get(j);
                Integer other = ratings.get(second.player);
                if (other == null || first.casual != second.casual) {
                    continue;
                }
                if (first.casual) {
                    return new Pair(first, second);
                }
                long diff = Math.abs((long) rating - other);
                if (diff <= window && diff < distance) {
                    best = second;
                    distance = diff;
                }
            }
            if (best != null) {
                return new Pair(first, best);
            }
        }
        return null;
    }

    /** 玩家取消或重新排队后，旧快照不能拿走新入队的名额。 */
    synchronized boolean claim(Pair pair) {
        if (tickets.get(pair.first.player) != pair.first || tickets.get(pair.second.player) != pair.second) {
            return false;
        }
        remove(pair.first.player);
        remove(pair.second.player);
        return true;
    }
}
