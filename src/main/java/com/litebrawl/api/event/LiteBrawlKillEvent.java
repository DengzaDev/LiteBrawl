package com.litebrawl.api.event;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

import java.util.List;
import java.util.UUID;

/** Called after a player death has been settled. */
public final class LiteBrawlKillEvent extends LiteBrawlEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player killer;
    private final Player victim;
    private final long coins;
    private final long experience;
    private final long bounty;
    private final List<UUID> assistants;

    public LiteBrawlKillEvent(LiteBrawlPlugin plugin, Player killer, Player victim,
                              long coins, long experience, long bounty, List<UUID> assistants) {
        super(plugin);
        this.killer = killer;
        this.victim = victim;
        this.coins = coins;
        this.experience = experience;
        this.bounty = bounty;
        this.assistants = List.copyOf(assistants);
    }

    public Player getKiller() {
        return killer;
    }

    public Player getVictim() {
        return victim;
    }

    public long getCoins() {
        return coins;
    }

    public long getExperience() {
        return experience;
    }

    public long getBounty() {
        return bounty;
    }

    public List<UUID> getAssistants() {
        return assistants;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
