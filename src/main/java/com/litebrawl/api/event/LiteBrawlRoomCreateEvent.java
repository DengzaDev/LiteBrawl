package com.litebrawl.api.event;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.event.HandlerList;

/** Called after a private room is created. */
public final class LiteBrawlRoomCreateEvent extends LiteBrawlEvent {

    private static final HandlerList HANDLERS = new HandlerList();
    private final String roomId;
    private final String ownerName;
    private final boolean duelRoom;

    public LiteBrawlRoomCreateEvent(LiteBrawlPlugin plugin, String roomId,
                                    String ownerName, boolean duelRoom) {
        super(plugin);
        this.roomId = roomId;
        this.ownerName = ownerName;
        this.duelRoom = duelRoom;
    }

    public String getRoomId() {
        return roomId;
    }

    public String getOwnerName() {
        return ownerName;
    }

    public boolean isDuelRoom() {
        return duelRoom;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
