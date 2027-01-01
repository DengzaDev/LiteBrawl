package com.litebrawl.game;

import java.util.Locale;

/** 单局统计的不可变快照。endedAt 为 0 时表示仍在进行的公共战场。 */
public record BattleReport(String map, long endedAt, int kills, int deaths, int assists,
                           double dealt, double taken, int shots, int hits, int bestCombo,
                           int bestStreak, long longestSeconds, long coins, long experience) {
    public double accuracy() {
        return shots == 0 ? 0.0D : 100.0D * hits / shots;
    }

    public double kd() {
        return kills / (double) Math.max(1, deaths);
    }

    String placeholders(String template) {
        return com.litebrawl.util.Msg.replace(template, "map", map,
                "kills", Integer.toString(kills), "deaths", Integer.toString(deaths),
                "assists", Integer.toString(assists), "kd", String.format(Locale.ROOT, "%.2f", kd()),
                "dealt", String.format(Locale.ROOT, "%.1f", dealt),
                "taken", String.format(Locale.ROOT, "%.1f", taken),
                "shots", Integer.toString(shots), "hits", Integer.toString(hits),
                "accuracy", shots == 0 ? "—" : String.format(Locale.ROOT, "%.1f%%", accuracy()),
                "combo", Integer.toString(bestCombo), "streak", Integer.toString(bestStreak),
                "survival", longestSeconds / 60 + "分" + longestSeconds % 60 + "秒",
                "coins", Long.toString(coins), "exp", Long.toString(experience));
    }
}
