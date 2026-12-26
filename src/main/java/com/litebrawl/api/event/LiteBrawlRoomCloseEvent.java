package com.litebrawl.api.event;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.event.HandlerList;

/** Called after a private room is closed. */
public final class LiteBrawlRoomCloseEvent extends LiteBrawlEvent {

    private static final HandlerList HANDLERS = new HandlerList();
    private final String roomId;
    private final String ownerName;

    public LiteBrawlRoomCloseEvent(LiteBrawlPlugin plugin, String roomId, String ownerName) {
        super(plugin);
        this.roomId = roomId;
        this.ownerName = ownerName;
    }

    public String getRoomId() {
        return roomId;
    }

    public String getOwnerName() {
        return ownerName;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
