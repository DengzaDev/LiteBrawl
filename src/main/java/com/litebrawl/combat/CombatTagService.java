package com.litebrawl.combat;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import org.bukkit.entity.Player;

import java.util.UUID;

/**
 * 战斗模式（战斗标签）。
 *
 * <p>玩家之间发生伤害后进入战斗模式，持续 N 秒（config）。期间禁止 /spawn、返回大厅、
 * 打开商店等「跑路」操作。侧边栏可用 %combat% 看剩余秒数。</p>
 *
 * <p><b>退出不清标签</b>（N5）：退出时保留标签并记下退出时刻，
 * 重连后 30 秒内仍然算「战斗中」，不能靠拔线跑掉。
 * 纯逻辑在 {@link CombatTagLedger} 里（不依赖 Bukkit，可直接单测）。</p>
 */
public final class CombatTagService {

    private final LiteBrawlPlugin plugin;
    private final CombatTagLedger ledger = new CombatTagLedger();

    public CombatTagService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void tag(Player player) {
        int seconds = plugin.settings().combatTagSeconds();
        if (seconds <= 0) {
            return;
        }
        UUID uuid = player.getUniqueId();
        boolean wasInCombat = inCombat(player);
        ledger.tag(uuid, System.currentTimeMillis() + seconds * 1000L);
        if (!wasInCombat && notify(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>进入战斗模式</red> <dark_gray>·</dark_gray> <gray>%seconds% 秒内无法回城</gray>",
                    "seconds", String.valueOf(seconds));
        }
    }

    public boolean inCombat(Player player) {
        UUID uuid = player.getUniqueId();
        long now = System.currentTimeMillis();
        CombatTagLedger.TagState state = ledger.tagState(uuid, now);
        if (state == CombatTagLedger.TagState.JUST_EXPIRED && notify(player)) {
            Msg.info(player, plugin.settings().prefix(), "<green>已脱离战斗模式。</green>");
        }
        return ledger.inCombat(uuid, now);
    }

    public int remainingSeconds(Player player) {
        return ledger.remainingSeconds(player.getUniqueId(), System.currentTimeMillis());
    }

    private boolean notify(Player player) {
        return plugin.settings().combatTagNotify() && plugin.playerSettings().combatNotify(player);
    }

    /**
     * 玩家退出：保留战斗标签并记下退出时刻（N5）。
     *
     * <p>原来这里直接 {@code clear}，拔线重连就等于免费脱战。</p>
     */
    public void markQuit(UUID uuid) {
        if (uuid == null) {
            return;
        }
        ledger.markQuit(uuid, System.currentTimeMillis());
    }

    /** 彻底清掉（死亡 / 管理员操作时用）。 */
    public void clear(UUID uuid) {
        ledger.clear(uuid);
    }

    public void clearAll() {
        ledger.clearAll();
    }
}
