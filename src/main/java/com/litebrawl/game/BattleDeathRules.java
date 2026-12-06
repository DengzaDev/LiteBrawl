package com.litebrawl.game;

/**
 * 「这次死亡算不算死在战场上」的判定（R4）。
 *
 * <p>大厅就建在地图世界里，所以只看「是不是地图世界」是不够的：
 * 大厅里 /kill 会被当成战场死亡 —— 开了观战就被切成观战并锁 30 秒，
 * 开了自动再进场就直接被送进战场。</p>
 *
 * <p>真正的判据是「玩家当时确实在战场里」（{@code playing} 集合），
 * 与 {@code CombatListener} 的口径一致。</p>
 */
public final class BattleDeathRules {

    private BattleDeathRules() {
    }

    /**
     * @param playing  玩家死亡时是否在战场（{@code GameService#isPlaying}）
     * @param mapWorld 玩家死亡时是否在地图世界里
     * @return true = 算死在战场上（可以进观战 / 自动再进场）
     */
    public static boolean diedInBattle(boolean playing, boolean mapWorld) {
        return playing && mapWorld;
    }
}
