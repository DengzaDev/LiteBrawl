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

    /**
     * 待发放队列的硬上限（N2）。
     *
     * <p>队列是一列文本，长度有限：一件编码约 39–45 字节，100 件就超过原来的
     * {@code VARCHAR(4096)}，MySQL 严格模式下会让**整行**保存失败（硬币、经验一起不落库）。
     * 64 件足够覆盖"进战场前顺手买几件"的正常玩法，同时让序列化后的大小始终在 TEXT 容量内。</p>
     */
    public static final int MAX_PENDING_ITEMS = 64;

    /**
     * 待发放列的最大序列化字节数（UTF-8）。
     *
     * <p>MySQL 的 TEXT 是 65535 字节，这里留出余量（行内其他列、字符集差异），
     * 超了就按整件丢弃最末几件并 warn —— 宁可少发一件，也不要让整行写不进去（N2）。</p>
     */
    public static final int MAX_PENDING_ITEMS_BYTES = 60_000;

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

    /**
     * 载入完成前累积的改动（N4）。
     *
     * <p>玩家数据还在异步载入时，管理员的 {@code /lb coins give}、击杀收益、
     * 改设置都作用在这个占位对象上；原来 {@link #hydrateFrom(Profile)} 是整体赋值，
     * 库里的数据一进来就把这些改动全冲掉了 —— 管理员看到的却是「已发放」。</p>
     *
     * <p>这里把载入前的改动记成增量，hydrate 时叠加到库里的真值上，而不是覆盖。</p>
     */
    private long pendingCoins;
    private long pendingExperience;
    /**
     * 载入期间「设定为某个具体值」的意图（null = 没有设定，只有增量）。
     *
     * <p>{@code /lb coins set X 500} 的意思是「余额就是 500」，不是「在原值上加 500」——
     * 库里到底有多少钱这时候还不知道，所以只能把绝对值单独记一份，
     * hydrate 时直接用它，而不是拿它去加库里的余额。</p>
     */
    private Long pendingCoinsValue;
    private Long pendingExperienceValue;
    /** 载入前被改过的个人设置；值为 null 表示「这一项要删掉」。 */
    private final Map<String, String> pendingSettings = new LinkedHashMap<>();
    /** hydrate 时叠加过改动：需要再落一次库。 */
    private boolean resaveNeeded;

    /**
     * 已发放的批次号（R3）。
     *
     * <p>「至多一次」原来靠「同步落库成功才发放」保证，代价是进战场时主线程要等
     * 最多 5 秒（库慢或库挂时每个进战场的玩家都按住主线程）。
     * 现在改成批次号：发放前先在内存里登记批次、异步落库，
     * 落库成功后才把物品交给玩家；重复批次直接丢弃。</p>
     *
     * <p>这个值会落库，所以重启后批次号不会从头开始，
     * 旧批次不会和新的批次撞号。</p>
     */
    private long deliveredBatch;
    /** 内存里的批次计数器（重启后从 {@link #deliveredBatch} 接上）。 */
    private long deliveryBatchSeq;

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
        /**
         * 已发放的批次号（R3）：落库后重启靠它比对，重复批次直接丢弃。
         */
        public final long deliveredBatch;
        /**
         * 这一列因为超出 {@link #MAX_PENDING_ITEMS_BYTES} 被丢弃了几件（0 = 全都写下了）。
         * 由保存方打日志：Profile 本身不持有 logger，也不该为一条日志去依赖插件。
         */
        public final int droppedPendingItems;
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
            PendingText pending = profile.serializePendingItemsLocked();
            this.pendingItems = pending.text;
            this.droppedPendingItems = pending.dropped;
            this.quiverBonus = profile.quiverBonus;
            this.deliveredBatch = profile.deliveredBatch;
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
        boolean changed = hasPendingChanges();
        this.hydrated = true;
        // 载入期间攒下的改动必须落库，不能因为「确认了数据有效」就被当成干净状态
        this.dirty = changed;
        this.resaveNeeded = changed;
        clearPending();
    }

    /**
     * 把刚读到的那份数据灌进**同一个实例**，而不是换掉缓存里的对象。
     *
     * <p>这样即使有别的服务已经拿到了这个 Profile 的引用（侧边栏、展示名），
     * 载入完成后它们看到的也是真实数据，不会拿着一个已经作废的对象。</p>
     *
     * <p><b>载入期间发生的改动不会被覆盖</b>（N4）：这些改动记在
     * {@link #pendingCoins} / {@link #pendingExperience} / {@link #pendingSettings} 里，
     * 这里叠加到库里的真值上，而不是整体赋值盖掉。</p>
     */
    public synchronized void hydrateFrom(Profile other) {
        boolean merged = hasPendingChanges();
        // 「设定为具体值」优先：那是管理员的绝对意图，不能拿它去加库里的余额
        this.coins = pendingCoinsValue != null
                ? Math.max(0L, pendingCoinsValue)
                : safeAdd(other.coins, pendingCoins);
        this.experience = pendingExperienceValue != null
                ? Math.max(0L, pendingExperienceValue)
                : safeAdd(other.experience, pendingExperience);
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
        // 待发放队列：购买时未载入会被商店直接拒绝，所以这里以库里的为准即可
        this.pendingItems.clear();
        this.pendingItems.addAll(other.pendingItems);
        // 载入期间被改过的个人设置盖在库里的值上面（null = 这一项要删掉）
        for (Map.Entry<String, String> entry : pendingSettings.entrySet()) {
            if (entry.getValue() == null) {
                this.settings.remove(entry.getKey());
            } else {
                this.settings.put(entry.getKey(), entry.getValue());
            }
        }
        this.hydrated = true;
        // 叠加过改动 = 内存里的值与库里不一致，必须再落一次库
        this.dirty = merged;
        this.resaveNeeded = merged;
        clearPending();
    }

    /** 清掉「载入期间攒下的改动」标记（合并完成 / 确认数据有效之后）。 */
    private void clearPending() {
        pendingCoins = 0L;
        pendingExperience = 0L;
        pendingCoinsValue = null;
        pendingExperienceValue = null;
        pendingSettings.clear();
    }

    /** 载入期间是否攒下了改动。 */
    public synchronized boolean hasPendingChanges() {
        return pendingCoins != 0L || pendingExperience != 0L
                || pendingCoinsValue != null || pendingExperienceValue != null
                || !pendingSettings.isEmpty();
    }

    /** hydrate 时叠加过改动：调用方需要再存一次库。 */
    public synchronized boolean needsResave() {
        return resaveNeeded;
    }

    /** 攒下的硬币增量（诊断用）。 */
    public synchronized long pendingCoins() {
        return pendingCoins;
    }

    /** 攒下的经验增量（诊断用）。 */
    public synchronized long pendingExperience() {
        return pendingExperience;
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
        long next = Math.max(0L, coins);
        if (!hydrated) {
            // 载入期间只能记「意图」：绝对值单独记一份，hydrate 时直接用它（N4）
            pendingCoinsValue = next;
            pendingCoins = 0L;
        }
        this.coins = next;
        touch();
    }

    public synchronized void addCoins(long amount) {
        this.coins = safeAdd(this.coins, amount);
        if (!hydrated) {
            if (pendingCoinsValue != null) {
                pendingCoinsValue = safeAdd(pendingCoinsValue, amount);
            } else {
                pendingCoins = safeAdd(pendingCoins, amount);
            }
        }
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
        if (!hydrated) {
            if (pendingCoinsValue != null) {
                pendingCoinsValue = Math.max(0L, pendingCoinsValue - amount);
            } else {
                pendingCoins = safeAdd(pendingCoins, -amount);
            }
        }
        touch();
        return true;
    }

    public synchronized long getExperience() {
        return experience;
    }

    public synchronized void setExperience(long experience) {
        long next = Math.max(0L, experience);
        if (!hydrated) {
            pendingExperienceValue = next;
            pendingExperience = 0L;
        }
        this.experience = next;
        touch();
    }

    public synchronized void addExperience(long amount) {
        this.experience = safeAdd(this.experience, amount);
        if (!hydrated) {
            if (pendingExperienceValue != null) {
                pendingExperienceValue = safeAdd(pendingExperienceValue, amount);
            } else {
                pendingExperience = safeAdd(pendingExperience, amount);
            }
        }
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
        if (!hydrated) {
            // 载入期间被改过的项，hydrate 时盖在库里的值上面（N4）；null = 这一项要删掉
            pendingSettings.put(key, value);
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

    /**
     * 记一件已付费、等进战场时再发的物品（参数是 {@code ShopService} 的编码串）。
     *
     * @return false 表示队列已满（{@link #MAX_PENDING_ITEMS}），调用方必须**退款或拒绝购买**，
     *         不能扣了钱又不入队（N2）
     */
    public synchronized boolean addPendingItem(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return false;
        }
        if (pendingItems.size() >= MAX_PENDING_ITEMS) {
            return false;
        }
        pendingItems.add(encoded);
        touch();
        return true;
    }

    public synchronized boolean pendingItemsFull() {
        return pendingItems.size() >= MAX_PENDING_ITEMS;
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

    /**
     * 把刚取走的那批物品放回队列（落库失败时回滚）。
     *
     * <p>只有 {@code drainPendingItems()} 的返回值应该喂进来：这批条目已经过上限校验，
     * 这里不再按 {@link #MAX_PENDING_ITEMS} 截断，否则回滚会变成"真的丢件"。</p>
     */
    public synchronized void restorePendingItems(List<String> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        pendingItems.clear();
        for (String item : items) {
            if (item != null && !item.isBlank()) {
                pendingItems.add(item);
            }
        }
        touch();
    }

    /** 序列化成 {@code a;b;c} 存一列；分号只做分隔，编码里不允许出现。 */
    public synchronized String serializePendingItems() {
        return serializePendingItemsLocked().text;
    }

    /** 序列化结果：文本 + 因超长被丢弃的件数。 */
    private static final class PendingText {
        private final String text;
        private final int dropped;

        private PendingText(String text, int dropped) {
            this.text = text;
            this.dropped = dropped;
        }
    }

    /**
     * 按**整件**拼到 UTF-8 字节上限为止，绝不切半件。
     *
     * <p>超长时丢最末几件并让保存方 warn：切半件的编码在 {@code decodePending} 里会被判非法跳过，
     * 表现为"付了钱没拿到货"，比明确丢件更难查（N2）。</p>
     */
    private PendingText serializePendingItemsLocked() {
        StringBuilder sb = new StringBuilder();
        int bytes = 0;
        int kept = 0;
        for (String item : pendingItems) {
            int itemBytes = item.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            int separator = kept == 0 ? 0 : 1;
            if (bytes + separator + itemBytes > MAX_PENDING_ITEMS_BYTES) {
                break;
            }
            if (separator == 1) {
                sb.append(';');
            }
            sb.append(item);
            bytes += separator + itemBytes;
            kept++;
        }
        return new PendingText(sb.toString(), pendingItems.size() - kept);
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

    // ---------------- 发放批次（R3） ----------------

    /**
     * 分配一个新的发放批次号。
     *
     * <p>单调递增，且不会与已落库的批次号相撞：批次号既是「这一批已经发放」的标识，
     * 也是重复发放的拦截键（后来的批次一旦提交，早先那一批直接丢弃）。</p>
     */
    public synchronized long nextDeliveryBatch() {
        long next = Math.max(deliveredBatch, deliveryBatchSeq) + 1L;
        deliveryBatchSeq = next;
        return next;
    }

    /** 已发放的批次号。 */
    public synchronized long deliveredBatch() {
        return deliveredBatch;
    }

    /**
     * 记录「这一批已经发放」。
     *
     * <p>必须与清空待发放队列在**同一次落库**里写进去，
     * 否则崩服时会出现「东西发了但记录没写」或「记录写了但东西没发」的不一致。</p>
     */
    public synchronized void setDeliveredBatch(long batch) {
        this.deliveredBatch = batch;
        if (batch > deliveryBatchSeq) {
            this.deliveryBatchSeq = batch;
        }
    }

    /**
     * 这个批次还是当前批次吗？
     *
     * <p>false 表示已经有更新的批次提交了，这一批必须丢弃（重复批次直接丢弃）。</p>
     */
    public synchronized boolean isCurrentBatch(long batch) {
        return deliveredBatch == batch;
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
