package com.litebrawl.api.event;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

/** Called when a quest is claimed in the progression center. */
public final class LiteBrawlQuestCompleteEvent extends LiteBrawlEvent {

    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String questId;
    private final long coins;
    private final long experience;

    public LiteBrawlQuestCompleteEvent(LiteBrawlPlugin plugin, Player player,
                                       String questId, long coins, long experience) {
        super(plugin);
        this.player = player;
        this.questId = questId;
        this.coins = coins;
        this.experience = experience;
    }

    public Player getPlayer() {
        return player;
    }

    public String getQuestId() {
        return questId;
    }

    public long getCoins() {
        return coins;
    }

    public long getExperience() {
        return experience;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
