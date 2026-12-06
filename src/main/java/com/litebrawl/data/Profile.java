package com.litebrawl.data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 单个玩家的持久化数据。
 *
 * <p><b>线程模型</b>：这个对象会被主线程（游戏逻辑）和异步保存线程同时访问。
 * 所有状态读写都加了锁，保存时走 {@link #snapshot()} 取一份**不可变快照**，
 * 避免出现「coins 读到新值、经验读到旧值」这种撕裂，也避免保存线程遍历集合时
 * 撞上主线程改装外观抛出 {@code ConcurrentModificationException}。</p>
 *
 * <p>另外用 {@link #revision} 记录修改次数：保存完成后只有在版本没变时才清 dirty，
 * 否则「保存期间又改了一次」的修改会被误判为已落库而丢掉。</p>
 */
public final class Profile {

    private final UUID uuid;
    private String name;
    private long coins;
    private long experience;
    private int kills;
    private int deaths;
    private int assists;
    private volatile boolean dirty;
    /** 每次修改自增，用于判断异步保存期间是否又被改过。 */
    private long revision;
    /**
     * 是否已经从数据库读到过真实数据。
     *
     * <p>主线程 {@code ProfileService.get()} 不再读库，缓存未命中时先建一个空占位对象并异步载入。
     * 在载入完成前这个标记是 false：此时保存会把库里的真实余额覆盖成 0，必须跳过。
     * 库里没有这行（新玩家）时也要显式标记，否则永远存不进去。</p>
     */
    private volatile boolean hydrated;

    /** 已购买的外观 id 与「类别 -> 已装备 id」 */
    private final Set<String> ownedCosmetics = new LinkedHashSet<>();
    private final Map<String, String> equippedCosmetics = new LinkedHashMap<>();
    /** 个人设置：sidebar/tab/combat-notify/sounds/layout ... */
    private final Map<String, String> settings = new LinkedHashMap<>();
    /** 商店已买、还没在进战场时发放的物品（编码后的字符串，见 ShopService 的编解码） */
    private final List<String> pendingItems = new ArrayList<>();
    /** 商店买的箭袋扩容格数（永久解锁，上限由 kit.max-arrow-bonus 限制） */
    private int quiverBonus;

    public Profile(UUID uuid, String name) {
        this.uuid = uuid;
        this.name = name == null ? "unknown" : name;
    }

    /**
     * 不可变快照：保存线程只读它，绝不再碰 Profile 本体。
     */
    public static final class Snapshot {

        public final UUID uuid;
        public final String name;
        public final long coins;
        public final long experience;
        public final int kills;
        public final int deaths;
        public final int assists;
        public final String cosmetics;
        public final String settings;
        public final String pendingItems;
        public final int quiverBonus;
        /** 生成快照时的版本号，保存完成后用它判断要不要清 dirty。 */
        public final long revision;

        private Snapshot(Profile profile) {
            this.uuid = profile.uuid;
            this.name = profile.name;
            this.coins = profile.coins;
            this.experience = profile.experience;
            this.kills = profile.kills;
            this.deaths = profile.deaths;
            this.assists = profile.assists;
            this.cosmetics = profile.serializeCosmeticsLocked();
            this.settings = profile.serializeSettingsLocked();
            this.pendingItems = profile.serializePendingItemsLocked();
            this.quiverBonus = profile.quiverBonus;
            this.revision = profile.revision;
        }
    }

    /** 取一份一致快照（序列化也在锁内完成）。 */
    public synchronized Snapshot snapshot() {
        return new Snapshot(this);
    }

    /** 是否已经拿到库里的真实数据；false 时禁止保存（否则会把真实余额覆盖成 0）。 */
    public boolean isHydrated() {
        return hydrated;
    }

    /** 库里没有这行：当前这些 0 就是正确值，可以入库了。 */
    public synchronized void markHydrated() {
        this.hydrated = true;
        this.dirty = false;
    }

    /**
     * 把刚读到的那份数据灌进**同一个实例**，而不是换掉缓存里的对象。
     *
     * <p>这样即使有别的服务已经拿到了这个 Profile 的引用（侧边栏、展示名），
     * 载入完成后它们看到的也是真实数据，不会拿着一个已经作废的对象。</p>
     */
    public synchronized void hydrateFrom(Profile other) {
        this.coins = other.coins;
        this.experience = other.experience;
        this.kills = other.kills;
        this.deaths = other.deaths;
        this.assists = other.assists;
        this.quiverBonus = other.quiverBonus;
        this.ownedCosmetics.clear();
        this.ownedCosmetics.addAll(other.ownedCosmetics);
        this.equippedCosmetics.clear();
        this.equippedCosmetics.putAll(other.equippedCosmetics);
        this.settings.clear();
        this.settings.putAll(other.settings);
        this.pendingItems.clear();
        this.pendingItems.addAll(other.pendingItems);
        this.hydrated = true;
        this.dirty = false;
    }

    /**
     * 保存成功后调用：只有当保存期间没有再改动，才清掉脏标记。
     *
     * @param savedRevision 快照里的版本号
     */
    public synchronized void markSaved(long savedRevision) {
        if (this.revision == savedRevision) {
            this.dirty = false;
        }
    }

    private void touch() {
        this.revision++;
        this.dirty = true;
    }

    public UUID getUuid() {
        return uuid;
    }

    public synchronized String getName() {
        return name;
    }

    public synchronized void setName(String name) {
        if (name != null && !name.equals(this.name)) {
            this.name = name;
            touch();
        }
    }

    public synchronized long getCoins() {
        return coins;
    }

    public synchronized void setCoins(long coins) {
        this.coins = Math.max(0L, coins);
        touch();
    }

    public synchronized void addCoins(long amount) {
        this.coins = safeAdd(this.coins, amount);
        touch();
    }

    public synchronized boolean takeCoins(long amount) {
        if (amount <= 0) {
            return true;
        }
        if (this.coins < amount) {
            return false;
        }
        this.coins -= amount;
        touch();
        return true;
    }

    public synchronized long getExperience() {
        return experience;
    }

    public synchronized void setExperience(long experience) {
        this.experience = Math.max(0L, experience);
        touch();
    }

    public synchronized void addExperience(long amount) {
        this.experience = safeAdd(this.experience, amount);
        touch();
    }

    /**
     * 带溢出保护的非负加法。
     *
     * <p>原来写成 {@code Math.max(0, coins + amount)}，一旦溢出成负数就会被清零，
     * 表现为「超大余额再赚一笔，钱没了」。这里在溢出时饱和到 {@link Long#MAX_VALUE}。</p>
     */
    private static long safeAdd(long base, long delta) {
        long result = base + delta;
        if (((base ^ result) & (delta ^ result)) < 0L) {
            return delta > 0 ? Long.MAX_VALUE : 0L;
        }
        return Math.max(0L, result);
    }

    public synchronized int getKills() {
        return kills;
    }

    public synchronized void setKills(int kills) {
        this.kills = Math.max(0, kills);
        touch();
    }

    public synchronized void addKills(int amount) {
        this.kills = Math.max(0, this.kills + amount);
        touch();
    }

    public synchronized int getDeaths() {
        return deaths;
    }

    public synchronized void setDeaths(int deaths) {
        this.deaths = Math.max(0, deaths);
        touch();
    }

    public synchronized void addDeaths(int amount) {
        this.deaths = Math.max(0, this.deaths + amount);
        touch();
    }

    public synchronized int getAssists() {
        return assists;
    }

    public synchronized void setAssists(int assists) {
        this.assists = Math.max(0, assists);
        touch();
    }

    public synchronized void addAssists(int amount) {
        this.assists = Math.max(0, this.assists + amount);
        touch();
    }

    public boolean isDirty() {
        return dirty;
    }

    public synchronized void setDirty(boolean dirty) {
        this.dirty = dirty;
    }

    public synchronized double kd() {
        return deaths <= 0 ? kills : (double) kills / (double) deaths;
    }

    // ---------------- 外观 ----------------

    /** 返回副本：调用方遍历时不会和异步保存撞车。 */
    public synchronized Set<String> ownedCosmetics() {
        return new LinkedHashSet<>(ownedCosmetics);
    }

    public synchronized boolean ownsCosmetic(String id) {
        return id != null && ownedCosmetics.contains(id);
    }

    public synchronized void addCosmetic(String id) {
        if (id != null && ownedCosmetics.add(id)) {
            touch();
        }
    }

    public synchronized String equippedCosmetic(String category) {
        return equippedCosmetics.get(category);
    }

    public synchronized void equipCosmetic(String category, String id) {
        if (category == null) {
            return;
        }
        if (id == null) {
            equippedCosmetics.remove(category);
        } else {
            equippedCosmetics.put(category, id);
        }
        touch();
    }

    /** 序列化成 "id1,id2|KILL_MESSAGE=a;CHAT_EFFECT=b" 存一列。 */
    public synchronized String serializeCosmetics() {
        return serializeCosmeticsLocked();
    }

    private String serializeCosmeticsLocked() {
        StringBuilder sb = new StringBuilder(String.join(",", ownedCosmetics));
        sb.append('|');
        boolean first = true;
        for (Map.Entry<String, String> entry : equippedCosmetics.entrySet()) {
            if (!first) {
                sb.append(';');
            }
            first = false;
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sb.toString();
    }

    // ---------------- 个人设置 ----------------

    public synchronized String setting(String key, String fallback) {
        String value = settings.get(key);
        return value == null || value.isBlank() ? fallback : value;
    }

    public synchronized boolean settingBool(String key, boolean fallback) {
        String value = settings.get(key);
        return value == null ? fallback : Boolean.parseBoolean(value);
    }

    public synchronized void setSetting(String key, String value) {
        if (key == null) {
            return;
        }
        if (value == null) {
            settings.remove(key);
        } else {
            settings.put(key, value);
        }
        touch();
    }

    public void setSetting(String key, boolean value) {
        setSetting(key, String.valueOf(value));
    }

    public synchronized String serializeSettings() {
        return serializeSettingsLocked();
    }

    private String serializeSettingsLocked() {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> entry : settings.entrySet()) {
            if (!first) {
                sb.append(';');
            }
            first = false;
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sb.toString();
    }

    public synchronized void loadSettings(String raw) {
        settings.clear();
        if (raw != null && !raw.isBlank()) {
            for (String pair : raw.split(";")) {
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    settings.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                }
            }
        }
        dirty = false;
    }

    public synchronized void loadCosmetics(String raw) {
        ownedCosmetics.clear();
        equippedCosmetics.clear();
        if (raw != null && !raw.isBlank()) {
            String[] parts = raw.split("\\|", -1);
            if (parts.length > 0 && !parts[0].isBlank()) {
                for (String id : parts[0].split(",")) {
                    if (!id.isBlank()) {
                        ownedCosmetics.add(id.trim());
                    }
                }
            }
            if (parts.length > 1 && !parts[1].isBlank()) {
                for (String pair : parts[1].split(";")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0) {
                        equippedCosmetics.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                    }
                }
            }
        }
        dirty = false;
    }

    // ---------------- 商店待发放物品 ----------------

    /** 记一件已付费、等进战场时再发的物品（参数是 {@code ShopService} 的编码串）。 */
    public synchronized void addPendingItem(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return;
        }
        pendingItems.add(encoded);
        touch();
    }

    public synchronized List<String> pendingItems() {
        return new ArrayList<>(pendingItems);
    }

    /** 取走全部待发放物品并清空（发放一次就没了）。 */
    public synchronized List<String> drainPendingItems() {
        if (pendingItems.isEmpty()) {
            return List.of();
        }
        List<String> drained = new ArrayList<>(pendingItems);
        pendingItems.clear();
        touch();
        return drained;
    }

    /** 序列化成 {@code a;b;c} 存一列；分号只做分隔，编码里不允许出现。 */
    public synchronized String serializePendingItems() {
        return serializePendingItemsLocked();
    }

    private String serializePendingItemsLocked() {
        return String.join(";", pendingItems);
    }

    public synchronized void loadPendingItems(String raw) {
        pendingItems.clear();
        if (raw != null && !raw.isBlank()) {
            for (String item : raw.split(";")) {
                if (!item.isBlank()) {
                    pendingItems.add(item.trim());
                }
            }
        }
    }

    // ---------------- 箭袋扩容 ----------------

    public synchronized int quiverBonus() {
        return quiverBonus;
    }

    public synchronized void setQuiverBonus(int bonus) {
        int next = Math.max(0, bonus);
        if (next == quiverBonus) {
            return;
        }
        this.quiverBonus = next;
        touch();
    }
}
