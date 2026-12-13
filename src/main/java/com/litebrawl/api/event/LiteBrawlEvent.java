package com.litebrawl.api.event;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.event.Event;

/** Base class for public LiteBrawl integration events. */
public abstract class LiteBrawlEvent extends Event {

    private final LiteBrawlPlugin plugin;

    protected LiteBrawlEvent(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public LiteBrawlPlugin getPlugin() {
        return plugin;
    }
}
