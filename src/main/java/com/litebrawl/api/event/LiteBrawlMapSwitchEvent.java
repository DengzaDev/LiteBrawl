package com.litebrawl.api.event;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.event.HandlerList;

/** Called after the active map has changed and before players are sent to it. */
public final class LiteBrawlMapSwitchEvent extends LiteBrawlEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final String previousMapId;
    private final String newMapId;

    public LiteBrawlMapSwitchEvent(LiteBrawlPlugin plugin, String previousMapId, String newMapId) {
        super(plugin);
        this.previousMapId = previousMapId;
        this.newMapId = newMapId;
    }

    public String getPreviousMapId() {
        return previousMapId;
    }

    public String getNewMapId() {
        return newMapId;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
