package com.litebrawl.game;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/** 单个参赛者的本局数据，由 MatchSummaryService 持锁更新。 */
final class BattleStats {
    private static final long COMBO_WINDOW_MS = 3000L;
    private static final int MAX_TRACKED_ARROWS = 64;

    private int kills;
    private int deaths;
    private int assists;
    private double dealt;
    private double taken;
    private int shots;
    private int hits;
    private int combo;
    private int bestCombo;
    private UUID target;
    private long lastHit;
    private int streak;
    private int bestStreak;
    private long lifeStart = -1;
    private long longestLife;
    private long coins;
    private long experience;
    private final Set<UUID> arrows = new LinkedHashSet<>();

    void enter(long now) {
        if (lifeStart < 0) {
            lifeStart = now;
        }
    }

    void leave(long now) {
        longestLife = longest(now);
        lifeStart = -1;
        arrows.clear();
        streak = 0;
        resetCombo();
    }

    void death(boolean counted, long now) {
        if (counted) {
            deaths++;
        }
        leave(now);
    }

    void kill(boolean countsForStreak, long coins, long exp) {
        kills++;
        if (countsForStreak) {
            bestStreak = Math.max(bestStreak, ++streak);
        }
        this.coins += coins;
        experience += exp;
    }

    void assist(long coins, long exp) {
        assists++;
        this.coins += coins;
        experience += exp;
    }

    void shoot(UUID arrow) {
        if (arrow == null || !arrows.add(arrow)) {
            return;
        }
        shots++;
        if (arrows.size() > MAX_TRACKED_ARROWS) {
            arrows.remove(arrows.iterator().next());
        }
    }

    void hit(UUID victim, double damage, UUID arrow, long now) {
        if (victim == null || !Double.isFinite(damage) || damage <= 0.0D) {
            return;
        }
        dealt += damage;
        if (arrow != null && arrows.remove(arrow)) {
            hits++;
        }
        // 连击指对同一目标连续造成有效伤害；自己受击或中断三秒后重新计。
        combo = victim.equals(target) && now >= lastHit && now - lastHit <= COMBO_WINDOW_MS
                ? combo + 1 : 1;
        bestCombo = Math.max(bestCombo, combo);
        lastHit = now;
        target = victim;
    }

    void hurt(double damage) {
        if (Double.isFinite(damage) && damage > 0.0D) {
            taken += damage;
            resetCombo();
        }
    }

    private void resetCombo() {
        combo = 0;
        target = null;
    }

    private long longest(long now) {
        return lifeStart < 0 ? longestLife : Math.max(longestLife, now - lifeStart);
    }

    BattleReport snapshot(String map, long now, boolean finished) {
        return new BattleReport(map, finished ? now : 0L, kills, deaths, assists, dealt, taken,
                shots, hits, bestCombo, bestStreak, longest(now) / 1000L, coins, experience);
    }
}
