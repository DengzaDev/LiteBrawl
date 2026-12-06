package com.litebrawl.game;

/**
 * 一局的纯内存统计。不落库、不依赖 Bukkit。
 *
 * <p><b>统计口径（写死在这里，别处不要各算各的）</b>：</p>
 * <ul>
 *   <li>造成 / 受到伤害只统计<b>玩家对玩家</b>的最终伤害（{@code event.getFinalDamage()}，
 *       即护甲、附魔、抗性结算之后真正扣掉的血量，含吸收护盾吃掉的部分），
 *       环境伤害（掉岩浆、摔落、窒息）与假人造成的伤害都不计入；</li>
 *   <li>击杀只统计玩家击杀玩家，假人击杀不计；</li>
 *   <li>命中次数 = 成功结算的 PvP 伤害事件数；最长连击 = 连续命中次数，
 *       自己挨打或超过 {@link #comboWindowMillis} 没有再次命中就断连；</li>
 *   <li>硬币按「插件自身的发币 / 扣币入口」分别累计，得到的是获得与失去两个数，
 *       管理员用命令直接改余额不会出现在结算里。</li>
 * </ul>
 */
public final class RoundStats {

    /** 连击断连窗口：3 秒内没有再次命中就重新数。 */
    public static final long DEFAULT_COMBO_WINDOW_MILLIS = 3000L;

    private final long startedAtMillis;
    private final long comboWindowMillis;

    private double damageDealt;
    private double damageTaken;
    private int kills;
    private int hits;
    private int combo;
    private int longestCombo;
    private long coinsEarned;
    private long coinsSpent;

    private long lastHitAtMillis;
    private boolean ended;
    private long endedAtMillis;

    public RoundStats(long startedAtMillis) {
        this(startedAtMillis, DEFAULT_COMBO_WINDOW_MILLIS);
    }

    public RoundStats(long startedAtMillis, long comboWindowMillis) {
        this.startedAtMillis = startedAtMillis;
        this.comboWindowMillis = Math.max(1L, comboWindowMillis);
    }

    /** 造成一次 PvP 伤害：累计伤害、命中数、连击。 */
    public void dealtDamage(double amount, long nowMillis) {
        if (!(amount > 0.0D)) {
            return;
        }
        damageDealt += amount;
        hits++;
        if (combo > 0 && nowMillis - lastHitAtMillis <= comboWindowMillis) {
            combo++;
        } else {
            combo = 1;
        }
        longestCombo = Math.max(longestCombo, combo);
        lastHitAtMillis = nowMillis;
    }

    /** 受到一次 PvP 伤害：累计伤害并断连。 */
    public void tookDamage(double amount) {
        if (!(amount > 0.0D)) {
            return;
        }
        damageTaken += amount;
        combo = 0;
    }

    public void kill() {
        kills++;
    }

    /** 本局获得的硬币（击杀 / 助杀 / 领赏金 / 杀假人）。 */
    public void earnCoins(long amount) {
        if (amount > 0L) {
            coinsEarned += amount;
        }
    }

    /** 本局花掉的硬币（商店购买）。 */
    public void spendCoins(long amount) {
        if (amount > 0L) {
            coinsSpent += amount;
        }
    }

    /** 结束这一局（幂等：重复调用保留第一次的结束时间）。 */
    public void end(long nowMillis) {
        if (!ended) {
            ended = true;
            endedAtMillis = nowMillis;
        }
    }

    public boolean ended() {
        return ended;
    }

    public long survivedMillis(long nowMillis) {
        long end = ended ? endedAtMillis : nowMillis;
        return Math.max(0L, end - startedAtMillis);
    }

    public long startedAtMillis() {
        return startedAtMillis;
    }

    public long comboWindowMillis() {
        return comboWindowMillis;
    }

    public double damageDealt() {
        return damageDealt;
    }

    public double damageTaken() {
        return damageTaken;
    }

    public int kills() {
        return kills;
    }

    public int hits() {
        return hits;
    }

    public int combo() {
        return combo;
    }

    public int longestCombo() {
        return longestCombo;
    }

    public long coinsEarned() {
        return coinsEarned;
    }

    public long coinsSpent() {
        return coinsSpent;
    }
}
