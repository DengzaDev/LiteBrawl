package com.litebrawl.api.event;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

/** Called after a player respawns into the lobby. */
public final class LiteBrawlRespawnEvent extends LiteBrawlEvent {

    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;

    public LiteBrawlRespawnEvent(LiteBrawlPlugin plugin, Player player) {
        super(plugin);
        this.player = player;
    }

    public Player getPlayer() {
        return player;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
