package com.litebrawl.team;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 组队。
 *
 * <p>队伍只存在内存里（一局的事），人数上限由 team.max-size 控制（默认 8）。
 * 队友之间免伤；邀请通过可点击的聊天消息确认，或在大厅快捷栏的组队界面里点人邀请。</p>
 */
public final class TeamService implements Listener {

    private static final int GUI_SIZE = 27;
    private static final int SLOT_INFO = 4;
    private static final int HEAD_START = 9;
    private static final int HEAD_END = 17;
    private static final int SLOT_KICK = 20;
    private static final int SLOT_DISBAND = 23;
    private static final int SLOT_LEAVE = 22;

    private final LiteBrawlPlugin plugin;
    private final NamespacedKey teamKey;
    private final Map<UUID, Team> byPlayer = new LinkedHashMap<>();
    private final Map<UUID, Invite> invites = new LinkedHashMap<>();

    public TeamService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.teamKey = new NamespacedKey(plugin, "team_item");
    }

    /** 一支队伍。 */
    public static final class Team {
        private final String name;
        private final UUID leader;
        private final Set<UUID> members = new LinkedHashSet<>();

        private Team(String name, UUID leader) {
            this.name = name;
            this.leader = leader;
            this.members.add(leader);
        }

        public String name() {
            return name;
        }

        public UUID leader() {
            return leader;
        }

        /** 只读视图：外面拿不到内部集合，避免异步遍历时被改出 ConcurrentModificationException。 */
        public Set<UUID> members() {
            return java.util.Collections.unmodifiableSet(members);
        }

        public int size() {
            return members.size();
        }
    }

    /**
     * 待接受的邀请。
     *
     * <p>除了队伍名还记下**队长 UUID**：队伍名就是队长玩家名，队长解散后重建同名队伍、
     * 或者同名账号出现时，只按名字反查会解析到另一支队伍（D4）。</p>
     */
    private static final class Invite {
        private final String teamName;
        private final UUID leader;
        private final long expiresAt;

        private Invite(String teamName, UUID leader, long expiresAt) {
            this.teamName = teamName;
            this.leader = leader;
            this.expiresAt = expiresAt;
        }
    }

    /** 组队 GUI 的持有者。 */
    private static final class TeamHolder implements InventoryHolder {
        private Inventory inventory;
        private boolean memberMode;
        /** 主界面：每个头颅槽位对应的玩家 */
        private final List<UUID> candidates = new ArrayList<>();
        /** 踢人界面：每个头颅槽位对应的队员 */
        private final List<UUID> members = new ArrayList<>();

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    // ---------------- 查询 ----------------

    public Team teamOf(UUID uuid) {
        return byPlayer.get(uuid);
    }

    public boolean sameTeam(UUID a, UUID b) {
        Team team = byPlayer.get(a);
        return team != null && team.members.contains(b);
    }

    public String teamNameOf(UUID uuid) {
        Team team = byPlayer.get(uuid);
        return team == null ? "" : team.name;
    }

    public int sizeOf(UUID uuid) {
        Team team = byPlayer.get(uuid);
        return team == null ? 0 : team.size();
    }

    // ---------------- 操作 ----------------

    /**
     * @return null 表示成功，否则是**已经按玩家语言渲染好的**失败原因（不带前缀）
     */
    public String create(Player player) {
        if (byPlayer.containsKey(player.getUniqueId())) {
            return langText(player, "team.error.already-in-team");
        }
        String name = player.getName();
        if (findByName(name) != null) {
            name = plugin.messages().text(player, "team.default-name", "player", name);
        }
        Team team = new Team(name, player.getUniqueId());
        byPlayer.put(player.getUniqueId(), team);
        return null;
    }

    public String invite(Player from, Player target) {
        Team team = byPlayer.get(from.getUniqueId());
        if (team == null) {
            return langText(from, "team.error.no-team");
        }
        if (!team.leader.equals(from.getUniqueId())) {
            return langText(from, "team.error.leader-only-invite");
        }
        if (team.size() >= plugin.settings().teamMaxSize()) {
            return langText(from, "team.error.full", "max", String.valueOf(plugin.settings().teamMaxSize()));
        }
        if (team.members.contains(target.getUniqueId())) {
            return langText(from, "team.error.target-in-your-team");
        }
        if (byPlayer.containsKey(target.getUniqueId())) {
            return langText(from, "team.error.target-has-team");
        }

        invites.put(target.getUniqueId(), new Invite(team.name, team.leader,
                System.currentTimeMillis() + plugin.settings().teamInviteSeconds() * 1000L));
        // 顺带清掉过期邀请：没人接受的那些原来会一直留在 map 里（D15）
        pruneExpiredInvites();

        plugin.messages().send(from, "team.msg.invited", "target", target.getName());

        // 邀请消息按**被邀请人**的语言渲染：他看到的是自己看得懂的那句
        Component message = Msg.mini(plugin.messages().prefix(target)
                        + plugin.messages().text(target, "team.msg.invite-received",
                        "from", from.getName(), "team", team.name))
                .append(Msg.mini(plugin.messages().text(target, "team.msg.invite-accept"))
                        .clickEvent(ClickEvent.runCommand("/team accept")));
        target.sendMessage(message);
        return null;
    }

    public String accept(Player player) {
        pruneExpiredInvites();
        Invite invite = invites.get(player.getUniqueId());
        if (invite == null) {
            return langText(player, "team.error.no-invite");
        }
        if (System.currentTimeMillis() > invite.expiresAt) {
            invites.remove(player.getUniqueId());
            return langText(player, "team.error.invite-expired");
        }
        Team team = findByName(invite.teamName);
        // 名字只是显示用：真正校验的是「队长还是当初邀请你的那个人」，
        // 否则同名队伍会让玩家加入陌生人的队（D4）
        if (team == null || !team.leader.equals(invite.leader)) {
            invites.remove(player.getUniqueId());
            return langText(player, "team.error.invite-stale");
        }
        if (team.size() >= plugin.settings().teamMaxSize()) {
            invites.remove(player.getUniqueId());
            return langText(player, "team.error.full", "max", String.valueOf(plugin.settings().teamMaxSize()));
        }
        if (byPlayer.containsKey(player.getUniqueId())) {
            return langText(player, "team.error.already-in-team");
        }
        team.members.add(player.getUniqueId());
        byPlayer.put(player.getUniqueId(), team);
        invites.remove(player.getUniqueId());
        broadcastTeam(team, "team.broadcast.join", "player", player.getName());
        return null;
    }

    public String leave(Player player) {
        Team team = byPlayer.get(player.getUniqueId());
        if (team == null) {
            return langText(player, "team.error.not-in-team");
        }
        team.members.remove(player.getUniqueId());
        byPlayer.remove(player.getUniqueId());

        if (team.members.isEmpty()) {
            return null;
        }
        if (team.leader.equals(player.getUniqueId())) {
            UUID nextLeader = team.members.iterator().next();
            Team promoted = new Team(team.name, nextLeader);
            promoted.members.addAll(team.members);
            for (UUID member : promoted.members) {
                byPlayer.put(member, promoted);
            }
            broadcastTeam(promoted, "team.broadcast.leader-changed", "player", nameOf(nextLeader));
        } else {
            broadcastTeam(team, "team.broadcast.leave", "player", player.getName());
        }
        return null;
    }

    public void quit(Player player) {
        invites.remove(player.getUniqueId());
        leave(player);
    }

    public void clearAll() {
        byPlayer.clear();
        invites.clear();
    }

    // ---------------- 大厅物品与界面 ----------------

    /** 大厅里的组队物品；名字与 lore 按玩家自己的语言渲染。 */
    public ItemStack teamItem(Player viewer) {
        ItemStack stack = new ItemStack(plugin.settings().teamItemMaterial());
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(plugin.messages().text(viewer, "gui.lobby.team.name")));
            meta.lore(plugin.messages().lines(viewer, "gui.lobby.team.lore").stream().map(Msg::mini).toList());
            meta.getPersistentDataContainer().set(teamKey, PersistentDataType.STRING, "true");
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_UNBREAKABLE);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public boolean isTeamItem(ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && meta.getPersistentDataContainer().has(teamKey, PersistentDataType.STRING);
    }

    public void openGui(Player player) {
        TeamHolder holder = new TeamHolder();
        Inventory inventory = Bukkit.createInventory(holder, GUI_SIZE,
                Msg.mini(plugin.messages().text(player, "gui.team.title")));
        holder.inventory = inventory;

        Team team = teamOf(player.getUniqueId());
        inventory.setItem(SLOT_INFO, infoItem(team, player));
        inventory.setItem(SLOT_LEAVE, simple(Material.BARRIER,
                plugin.messages().text(player, "gui.team.item.leave")));
        if (team != null && team.leader.equals(player.getUniqueId())) {
            inventory.setItem(SLOT_KICK, simple(Material.IRON_DOOR,
                    plugin.messages().text(player, "gui.team.item.kick")));
            inventory.setItem(SLOT_DISBAND, simple(Material.TNT,
                    plugin.messages().text(player, "gui.team.item.disband")));
        }

        int slot = HEAD_START;
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (slot > HEAD_END) {
                break;
            }
            if (online.getUniqueId().equals(player.getUniqueId())) {
                continue;
            }
            if (team != null && team.members.contains(online.getUniqueId())) {
                continue;
            }
            inventory.setItem(slot++, head(online, player));
            holder.candidates.add(online.getUniqueId());
        }
        player.openInventory(inventory);
    }

    /** 踢人界面：列出所有队员。 */
    public void openMemberGui(Player player) {
        Team team = teamOf(player.getUniqueId());
        if (team == null || !team.leader.equals(player.getUniqueId())) {
            return;
        }
        TeamHolder holder = new TeamHolder();
        holder.memberMode = true;
        Inventory inventory = Bukkit.createInventory(holder, GUI_SIZE,
                Msg.mini(plugin.messages().text(player, "gui.team.member-title")));
        holder.inventory = inventory;

        int slot = 9;
        for (UUID member : team.members()) {
            if (member.equals(player.getUniqueId())) {
                continue;
            }
            Player online = Bukkit.getPlayer(member);
            if (online == null) {
                continue;
            }
            inventory.setItem(slot++, head(online, player));
            holder.members.add(member);
        }
        player.openInventory(inventory);
    }

    /** 队长踢人。 */
    public String kick(Player leader, UUID target) {
        Team team = teamOf(leader.getUniqueId());
        if (team == null) {
            return langText(leader, "team.error.no-team");
        }
        if (!team.leader.equals(leader.getUniqueId())) {
            return langText(leader, "team.error.leader-only-kick");
        }
        if (!team.members.contains(target)) {
            return langText(leader, "team.error.target-not-in-team");
        }
        team.members.remove(target);
        byPlayer.remove(target);
        Player online = Bukkit.getPlayer(target);
        if (online != null) {
            plugin.messages().send(online, "team.msg.kicked-you");
            broadcastTeam(team, "team.broadcast.kick", "player", online.getName());
        }
        return null;
    }

    /** 队长解散队伍。 */
    public String disband(Player leader) {
        Team team = teamOf(leader.getUniqueId());
        if (team == null) {
            return langText(leader, "team.error.no-team");
        }
        if (!team.leader.equals(leader.getUniqueId())) {
            return langText(leader, "team.error.leader-only-disband");
        }
        for (UUID member : new ArrayList<>(team.members)) {
            byPlayer.remove(member);
            Player online = Bukkit.getPlayer(member);
            if (online != null) {
                plugin.messages().send(online, "team.msg.disbanded-you");
            }
        }
        return null;
    }

    /** 失败原因：按玩家自己的语言渲染（不含前缀）。 */
    private String langText(Player player, String key, String... placeholders) {
        return plugin.messages().text(player, key, placeholders);
    }

    private ItemStack infoItem(Team team, Player viewer) {
        if (team == null) {
            return simple(Material.CHEST, plugin.messages().text(viewer, "gui.team.info.create"));
        }
        ItemStack stack = new ItemStack(Material.PAPER);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(plugin.messages().text(viewer, "gui.team.info.name", "name", team.name)));
            List<Component> lore = new ArrayList<>();
            lore.add(Msg.mini(plugin.messages().text(viewer, "gui.team.info.size",
                    "size", String.valueOf(team.size()),
                    "max", String.valueOf(plugin.settings().teamMaxSize()))));
            lore.add(Msg.mini(plugin.messages().text(viewer, "gui.team.info.members")));
            for (UUID member : team.members()) {
                lore.add(Msg.mini("<dark_gray> · </dark_gray><white>" + nameOf(member) + "</white>"
                        + (member.equals(team.leader)
                        ? plugin.messages().text(viewer, "gui.team.info.leader-mark") : "")));
            }
            meta.lore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack head(Player target, Player viewer) {
        ItemStack stack = com.litebrawl.util.Heads.of(target);
        if (stack.getItemMeta() instanceof SkullMeta skull) {
            skull.displayName(Msg.mini("<white>" + target.getName() + "</white>"));
            skull.lore(List.of(Msg.mini(plugin.messages().text(viewer, "gui.team.head.invite"))));
            stack.setItemMeta(skull);
        }
        return stack;
    }

    private ItemStack simple(Material material, String name) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Msg.mini(name));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    // ---------------- 事件 ----------------

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof TeamHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getInventory())) {
            return;
        }

        int slot = event.getRawSlot();
        if (slot == SLOT_INFO) {
            if (teamOf(player.getUniqueId()) == null) {
                String error = create(player);
                if (error == null) {
                    plugin.messages().send(player, "team.msg.created");
                } else {
                    plugin.messages().sendText(player, error);
                }
            }
            player.closeInventory();
            return;
        }
        if (slot == SLOT_LEAVE) {
            String error = leave(player);
            if (error == null) {
                plugin.messages().send(player, "team.msg.left");
            } else {
                plugin.messages().sendText(player, error);
            }
            player.closeInventory();
            return;
        }

        if (slot == SLOT_KICK) {
            player.closeInventory();
            openMemberGui(player);
            return;
        }
        if (slot == SLOT_DISBAND) {
            String error = disband(player);
            if (error == null) {
                plugin.messages().send(player, "team.msg.disbanded");
            } else {
                plugin.messages().sendText(player, error);
            }
            player.closeInventory();
            return;
        }

        // 用槽位映射取目标：头颅皮肤在离线服拿不到 owner，不能靠 metadata 识别
        UUID targetId = null;
        if (holder.memberMode) {
            int index = slot - HEAD_START;
            if (index >= 0 && index < holder.members.size()) {
                targetId = holder.members.get(index);
            }
        } else {
            int index = slot - HEAD_START;
            if (index >= 0 && index < holder.candidates.size()) {
                targetId = holder.candidates.get(index);
            }
        }
        if (targetId == null) {
            return;
        }
        if (holder.memberMode) {
            String error = kick(player, targetId);
            if (error == null) {
                player.closeInventory();
                openMemberGui(player);
                return;
            }
            plugin.messages().sendText(player, error);
            return;
        }
        Player target = Bukkit.getPlayer(targetId);
        if (target == null) {
            plugin.messages().send(player, "team.msg.target-offline");
            player.closeInventory();
            return;
        }
        String error = invite(player, target);
        if (error != null) {
            plugin.messages().sendText(player, error);
        }
        player.closeInventory();
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof TeamHolder) {
            event.setCancelled(true);
        }
    }

    // ---------------- 内部 ----------------

    private String nameOf(UUID uuid) {
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) {
            return online.getName();
        }
        return uuid.toString().substring(0, 8);
    }

    private Team findByName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (Team team : byPlayer.values()) {
            if (team.name.toLowerCase(Locale.ROOT).equals(lower)) {
                return team;
            }
        }
        return null;
    }

    /**
     * 队伍播报：**每个队员按自己的语言**收到同一条消息。
     *
     * <p>队里中英文混着的时候，「XX 加入了队伍」对每个人都要是他看得懂的那句。</p>
     */
    private void broadcastTeam(Team team, String key, String... placeholders) {
        List<CommandSender> recipients = new ArrayList<>();
        for (UUID member : team.members()) {
            Player online = Bukkit.getPlayer(member);
            if (online != null) {
                recipients.add(online);
            }
        }
        plugin.messages().sendEach(recipients, key, lang -> placeholders);
    }

    /** 清掉已经过期的邀请，避免 Map 长服上只增不减（D15）。 */
    private void pruneExpiredInvites() {
        long now = System.currentTimeMillis();
        invites.entrySet().removeIf(entry -> entry.getValue().expiresAt < now);
    }
}
