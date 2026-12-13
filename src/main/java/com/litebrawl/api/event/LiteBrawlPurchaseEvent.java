package com.litebrawl.api.event;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.shop.ShopItem;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** Called before coins are deducted for a shop purchase. */
public final class LiteBrawlPurchaseEvent extends LiteBrawlEvent implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final ShopItem item;
    private boolean cancelled;

    public LiteBrawlPurchaseEvent(LiteBrawlPlugin plugin, Player player, ShopItem item) {
        super(plugin);
        this.player = player;
        this.item = item;
    }

    public Player getPlayer() {
        return player;
    }

    public ShopItem getItem() {
        return item;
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
