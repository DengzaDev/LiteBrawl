package com.litebrawl.progress;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 成长中心：日/周任务、成就、赛季 ELO、精力和排行榜的统一界面。 */
public final class ProgressionGui implements Listener {

    private static final int SIZE = 54;

    public enum Page {
        DAILY, WEEKLY, ACHIEVEMENTS, SEASON, LEADERBOARD, HISTORY;

        public static Page byName(String raw) {
            if (raw == null) {
                return DAILY;
            }
            return switch (raw.toLowerCase(Locale.ROOT)) {
                case "week", "weekly", "每周", "周任务" -> WEEKLY;
                case "achievement", "achievements", "成就" -> ACHIEVEMENTS;
                case "season", "elo", "赛季", "精力" -> SEASON;
                case "leaderboard", "top", "rank", "排行", "排行榜" -> LEADERBOARD;
                case "history", "duel", "战绩", "历史", "约战历史" -> HISTORY;
                default -> DAILY;
            };
        }
    }

    private static final class Holder implements InventoryHolder {
        private final Page page;
        private final Map<Integer, String> quests = new HashMap<>();
        private Inventory inventory;

        private Holder(Page page) {
            this.page = page;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final LiteBrawlPlugin plugin;

    public ProgressionGui(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void open(Player player) {
        open(player, Page.DAILY);
    }

    public void open(Player player, Page page) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Page target = page == null ? Page.DAILY : page;
        Holder holder = new Holder(target);
        Inventory inventory = Bukkit.createInventory(holder, SIZE,
                Msg.mini(title(target)));
        holder.inventory = inventory;
        render(player, holder, inventory);
        player.openInventory(inventory);
    }

    private void render(Player player, Holder holder, Inventory inventory) {
        decorate(inventory);
        switch (holder.page) {
            case DAILY -> {
                renderQuests(player, holder, inventory,
                        ProgressionService.Scope.DAILY);
                renderDailyReward(player, inventory);
            }
            case WEEKLY -> renderQuests(player, holder, inventory,
                    ProgressionService.Scope.WEEKLY);
            case ACHIEVEMENTS -> renderAchievements(player, inventory);
            case SEASON -> renderSeason(player, inventory);
            case LEADERBOARD -> {
                renderLeaderboardLoading(inventory);
                plugin.progression().leaderboard(entries ->
                        refreshLeaderboard(player, holder, entries));
            }
            case HISTORY -> renderHistory(player, inventory);
        }
        renderNavigation(inventory, holder.page);
    }

    private void renderQuests(Player player, Holder holder, Inventory inventory,
                              ProgressionService.Scope scope) {
        List<ProgressionService.QuestView> views = plugin.progression().quests(player, scope);
        int slot = 10;
        for (ProgressionService.QuestView view : views) {
            Material material = view.claimed()
                    ? Material.GRAY_DYE
                    : view.complete() ? Material.CHEST : Material.BOOK;
            ItemStack item = item(material, view.claimed()
                            ? "<gray>" + view.def().name() + "（已领取）</gray>"
                            : view.complete()
                            ? "<green>" + view.def().name() + "（可领取）</green>"
                            : "<gold>" + view.def().name() + "</gold>",
                    "<gray>" + view.def().description() + "</gray>",
                    "<gray>进度：<white>" + view.progress() + " / "
                            + view.def().target() + "</white></gray>",
                    "<gray>奖励：<gold>" + view.def().rewardCoins() + " 硬币</gold>"
                            + " · <aqua>" + view.def().rewardExp() + " 经验</aqua>"
                            + (view.def().rewardEnergy() > 0
                            ? " · <green>" + view.def().rewardEnergy() + " 精力</green>" : "")
                            + "</gray>",
                    view.claimed() ? "<dark_gray>该周期奖励已领取</dark_gray>"
                            : view.complete() ? "<yellow>点击领取奖励</yellow>"
                            : "<dark_gray>完成任务后可领取</dark_gray>");
            inventory.setItem(slot, item);
            if (view.complete() && !view.claimed()) {
                holder.quests.put(slot, view.def().id());
            }
            slot += 9;
        }
    }

    private void renderDailyReward(Player player, Inventory inventory) {
        boolean available = plugin.progression().dailyAvailable(player);
        int streak = plugin.progression().nextDailyStreak(player);
        long coins = ProgressionService.dailyCoins(streak);
        long exp = ProgressionService.dailyExp(streak);
        inventory.setItem(8, item(
                available ? Material.CHEST : Material.ORANGE_DYE,
                available ? "<green>每日签到 · 可领取</green>"
                        : "<gray>每日签到 · 今日已领取</gray>",
                "<gray>连续签到：<yellow>" + streak + "</yellow> / 7 天</gray>",
                "<gray>今日奖励：<gold>" + coins + " 硬币</gold>"
                        + " · <aqua>" + exp + " 经验</aqua>"
                        + " · <green>10 精力</green></gray>",
                available ? "<yellow>点击领取</yellow>"
                        : "<dark_gray>明天再来可继续累计连续天数</dark_gray>"));
    }

    private void renderAchievements(Player player, Inventory inventory) {
        int slot = 10;
        for (ProgressionService.AchievementView view
                : plugin.progression().achievements(player)) {
            boolean unlocked = view.unlocked();
            int progress = view.def().metric() == ProgressionService.AchievementMetric.ELO
                    ? view.progress() : Math.min(view.progress(), view.def().target());
            inventory.setItem(slot, item(
                    unlocked ? Material.NETHER_STAR : Material.WRITTEN_BOOK,
                    (unlocked ? "<gold>" : "<gray>") + view.def().name()
                            + (unlocked ? " <green>已达成</green>" : "") + "</gold>",
                    "<gray>" + view.def().description() + "</gray>",
                    "<gray>进度：<white>" + progress + " / "
                            + view.def().target() + "</white></gray>",
                    "<gray>奖励：<gold>" + view.def().rewardCoins() + " 硬币</gold>"
                            + " · <aqua>" + view.def().rewardExp() + " 经验</aqua></gray>",
                    unlocked ? "<green>奖励已自动发放</green>"
                            : "<dark_gray>达到条件后自动解锁并发放</dark_gray>"));
            slot++;
            if (slot == 17) {
                slot = 19;
            } else if (slot == 26) {
                slot = 28;
            }
        }
    }

    private void renderSeason(Player player, Inventory inventory) {
        ProgressionService.SeasonView season = plugin.progression().season(player);
        int energy = plugin.progression().energy(player);
        inventory.setItem(11, item(Material.NETHER_STAR, "<gold>赛季段位</gold>" + " " + season.rank().badge(),
                "<gray>赛季：<white>" + season.season() + "</white></gray>",
                "<gray>ELO：<yellow>" + season.elo() + "</yellow></gray>",
                "<gray>段位：<white>" + season.rank().name() + "</white></gray>",
                "<gray>赛季结束奖励：<gold>"
                        + ProgressionService.seasonRewardCoins(season.rank().name())
                        + " 硬币</gold></gray>",
                "<dark_gray>ELO 每月随新赛季重置为 1000</dark_gray>"));
        inventory.setItem(13, item(Material.EXPERIENCE_BOTTLE, "<aqua>今日精力</aqua>",
                "<gray>可用精力：<green>" + energy + "</green> / "
                        + ProgressionService.MAX_ENERGY + "</gray>",
                "<gray>每场约战/重赛消耗 <yellow>"
                        + ProgressionService.DUEL_ENERGY_COST + "</yellow> 点</gray>",
                "<dark_gray>每天自动恢复满额；任务也会奖励精力</dark_gray>"));
        inventory.setItem(15, item(Material.IRON_SWORD, "<red>赛季战绩</red>",
                "<gray>完成对局：<white>" + season.games() + "</white></gray>",
                "<gray>胜场：<green>" + season.wins() + "</green></gray>",
                "<gray>负场：<red>" + season.losses() + "</red></gray>",
                season.games() == 0 ? "<dark_gray>胜率：-</dark_gray>"
                        : "<gray>胜率：<white>"
                        + Math.round(season.wins() * 100.0D / season.games())
                        + "%</white></gray>"));
        inventory.setItem(31, item(Material.PAPER, "<yellow>段位徽章预览</yellow>",
                season.rank().badge(),
                "<gray>可用 PlaceholderAPI：</gray>",
                "<dark_gray>%litebrawl_rank% · %litebrawl_elo%</dark_gray>"));
    }

    private void renderHistory(Player player, Inventory inventory) {
        List<ProgressionService.DuelHistoryEntry> history =
                plugin.progression().history(player);
        if (history.isEmpty()) {
            inventory.setItem(22, item(Material.BOOK, "<gray>暂无约战历史</gray>",
                    "<dark_gray>完成一场约战后会记录在这里</dark_gray>"));
            return;
        }
        int slot = 10;
        for (ProgressionService.DuelHistoryEntry entry : history) {
            String delta = (entry.eloDelta() >= 0 ? "+" : "")
                    + entry.eloDelta();
            String color = entry.win() ? "<green>" : "<red>";
            String close = entry.win() ? "green" : "red";
            inventory.setItem(slot, item(
                    entry.win() ? Material.LIME_STAINED_GLASS_PANE
                            : Material.RED_STAINED_GLASS_PANE,
                    color + (entry.win() ? "胜利" : "失败") + "</" + close + ">"
                            + " <gray>vs</gray> <white>" + entry.opponent() + "</white>",
                    "<gray>赛季：<white>" + entry.season() + "</white></gray>",
                    "<gray>ELO 变化：" + color + delta + "</" + close + "></gray>"));
            slot++;
            if (slot == 17) {
                slot = 19;
            } else if (slot == 26) {
                slot = 28;
            }
        }
    }

    private void renderLeaderboardLoading(Inventory inventory) {
        inventory.setItem(22, item(Material.CLOCK, "<yellow>正在统计本赛季排行榜…</yellow>",
                "<gray>正在异步读取玩家赛季数据</gray>"));
    }

    private void refreshLeaderboard(Player player, Holder holder,
                                    List<ProgressionService.LeaderEntry> entries) {
        if (!player.isOnline()
                || !(player.getOpenInventory().getTopInventory().getHolder() instanceof Holder live)
                || live != holder || holder.page != Page.LEADERBOARD) {
            return;
        }
        for (int index = 0; index < 10; index++) {
            int slot = 9 + index;
            if (index >= entries.size()) {
                setRaw(holder.inventory, slot, item(Material.GRAY_STAINED_GLASS_PANE,
                        "<dark_gray>暂无排名</dark_gray>"));
                continue;
            }
            ProgressionService.LeaderEntry entry = entries.get(index);
            Material material = switch (index) {
                case 0 -> Material.GOLD_BLOCK;
                case 1 -> Material.IRON_BLOCK;
                case 2 -> Material.COPPER_BLOCK;
                default -> Material.PLAYER_HEAD;
            };
            setRaw(holder.inventory, slot, item(material,
                    "<gold>#" + (index + 1) + " " + entry.name() + "</gold>",
                    "<gray>ELO：<yellow>" + entry.elo() + "</yellow></gray>",
                    "<gray>段位：" + entry.rank().badge() + "</gray>"));
        }
    }

    private void renderNavigation(Inventory inventory, Page page) {
        inventory.setItem(45, nav(Material.BOOK, "日任务", "<gold>每日 0 点重置</gold>"));
        inventory.setItem(46, nav(Material.ENCHANTED_BOOK, "周任务", "<gold>每周一重置</gold>"));
        inventory.setItem(47, nav(Material.NETHER_STAR, "成就", "<gold>自动解锁奖励</gold>"));
        inventory.setItem(48, nav(Material.EXPERIENCE_BOTTLE, "赛季 / 精力",
                "<gold>ELO、段位、徽章与精力</gold>"));
        inventory.setItem(49, nav(Material.GOLDEN_APPLE, "ELO 排行榜",
                "<gold>本赛季前 10 名</gold>"));
        inventory.setItem(51, nav(Material.WRITTEN_BOOK, "约战历史",
                "<gold>最近 8 场约战的胜负与 ELO 变化</gold>"));
        if (page == Page.DAILY || page == Page.WEEKLY) {
            inventory.setItem(50, item(Material.CHEST, "<green>一键领取已完成任务</green>",
                    "<gray>领取当前所有可领取的任务奖励</gray>",
                    "<yellow>点击领取</yellow>"));
        }
        inventory.setItem(53, item(Material.BARRIER, "<gray>关闭</gray>"));
    }

    private String title(Page page) {
        return switch (page) {
            case DAILY -> "<dark_gray>成长中心 · 日任务</dark_gray>";
            case WEEKLY -> "<dark_gray>成长中心 · 周任务</dark_gray>";
            case ACHIEVEMENTS -> "<dark_gray>成长中心 · 成就</dark_gray>";
            case SEASON -> "<dark_gray>成长中心 · 赛季与精力</dark_gray>";
            case LEADERBOARD -> "<dark_gray>成长中心 · ELO 排行榜</dark_gray>";
            case HISTORY -> "<dark_gray>成长中心 · 约战历史</dark_gray>";
        };
    }

    private ItemStack nav(Material material, String name, String... lore) {
        return item(material, "<yellow>" + name + "</yellow>", lore);
    }

    private ItemStack item(Material material, String name, String... lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(name));
            meta.lore(java.util.Arrays.stream(lore).map(Msg::mini).toList());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private void decorate(Inventory inventory) {
        ItemStack filler = item(Material.BLACK_STAINED_GLASS_PANE, "");
        for (int i = 0; i < SIZE; i++) {
            inventory.setItem(i, filler.clone());
        }
    }

    private void setRaw(Inventory inventory, int slot, ItemStack item) {
        if (inventory != null && slot >= 0 && slot < inventory.getSize()) {
            inventory.setItem(slot, item);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)
                || event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getInventory())) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot == 53) {
            player.closeInventory();
            return;
        }
        if (slot == 8 && holder.page == Page.DAILY) {
            var result = plugin.progression().claimDaily(player);
            if (!result.success()) {
                Msg.info(player, plugin.settings().prefix(),
                        "<gray>今日签到奖励已经领取过了。</gray>");
            }
            open(player, Page.DAILY);
            return;
        }
        if (slot >= 45 && slot <= 49) {
            open(player, switch (slot) {
                case 45 -> Page.DAILY;
                case 46 -> Page.WEEKLY;
                case 47 -> Page.ACHIEVEMENTS;
                case 48 -> Page.SEASON;
                default -> Page.LEADERBOARD;
            });
            return;
        }
        if (slot == 51) {
            open(player, Page.HISTORY);
            return;
        }
        if (slot == 50 && (holder.page == Page.DAILY
                || holder.page == Page.WEEKLY)) {
            int claimed = plugin.progression().claimAll(player);
            Msg.info(player, plugin.settings().prefix(), claimed > 0
                            ? "<green>已领取 %count% 个任务奖励。</green>"
                            : "<gray>当前没有可领取的任务奖励。</gray>",
                    "count", String.valueOf(claimed));
            open(player, holder.page);
            return;
        }
        String questId = holder.quests.get(slot);
        if (questId != null && plugin.progression().claim(player, questId)) {
            open(player, holder.page);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

}
