package com.litebrawl.api.event;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.map.LiteMap;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** Called before a player receives a kit and is teleported into the battlefield. */
public final class LiteBrawlJoinEvent extends LiteBrawlEvent implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final LiteMap map;
    private boolean cancelled;

    public LiteBrawlJoinEvent(LiteBrawlPlugin plugin, Player player, LiteMap map) {
        super(plugin);
        this.player = player;
        this.map = map;
    }

    public Player getPlayer() {
        return player;
    }

    public LiteMap getMap() {
        return map;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
