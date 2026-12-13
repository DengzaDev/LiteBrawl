package com.litebrawl.bot;

/** Persistent bot archetypes used by spawning, targeting and rewards. */
enum BotKind {
    MASTER_ZOMBIE(true, "<red>大师</red>", "<red>大师假人</red>"),
    NOVICE_ZOMBIE(false, "<gray>新手</gray>", "<gray>新手假人</gray>"),
    ARCHER_SKELETON(true, "<aqua>弓箭手</aqua>", "<aqua>弓箭手假人</aqua>");

    private final boolean hostile;
    private final String name;
    private final String rewardName;

    BotKind(boolean hostile, String name, String rewardName) {
        this.hostile = hostile;
        this.name = name;
        this.rewardName = rewardName;
    }

    boolean hostile() {
        return hostile;
    }

    String displayName() {
        return name;
    }

    String rewardName() {
        return rewardName;
    }
}
