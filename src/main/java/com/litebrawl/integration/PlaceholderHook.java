package com.litebrawl.integration;

import com.litebrawl.LiteBrawlPlugin;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;

/** Kept separate so the plugin can load without PlaceholderAPI installed. */
public final class PlaceholderHook {

    private static PlaceholderExpansion expansion;

    private PlaceholderHook() {
    }

    public static void start(LiteBrawlPlugin plugin) {
        if (expansion != null) {
            return;
        }
        expansion = new LiteBrawlPlaceholderExpansion(plugin);
        if (!expansion.register()) {
            expansion = null;
            throw new IllegalStateException("PlaceholderAPI 拒绝注册 litebrawl expansion");
        }
    }

    public static void stop() {
        if (expansion != null) {
            expansion.unregister();
            expansion = null;
        }
    }
}
