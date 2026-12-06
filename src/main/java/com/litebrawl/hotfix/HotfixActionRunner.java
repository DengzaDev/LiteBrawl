package com.litebrawl.hotfix;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Sound;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 热更新动作的解析与执行。
 *
 * <p>动作面是这套机制的重点（设计文档 §3.3）。分两类：</p>
 * <ul>
 *   <li><b>通知类</b>（{@code broadcast} / {@code title} / {@code sound} / {@code msg} / {@code actionbar} / {@code delay}）：
 *       三个档位都允许，攻击面约等于「改几个游戏数值 + 发几条消息」。</li>
 *   <li><b>执行类</b>（{@code console} / {@code cmd-as}）：strict 一律禁止；balanced 走白名单；
 *       permissive 才是原版行为（任意 console 命令 + 任意 cmd-as）。</li>
 * </ul>
 *
 * <p>{@code delay:} 的<b>内层动作同样要过白名单</b>——原版没有这道闸，
 * {@code delay:5:console:op xxx} 能把整个动作面绕过去。</p>
 *
 * <p>本类不碰 Bukkit 的部分是纯逻辑（{@link #parse} / {@link #validate}），可以直接在单元测试里跑；
 * 真正执行时才需要插件实例。</p>
 */
public final class HotfixActionRunner {

    /** 动作类型。 */
    public enum Type {
        BROADCAST,
        TITLE,
        SOUND,
        MSG,
        ACTIONBAR,
        CONSOLE,
        CMD_AS,
        DELAY
    }

    /** 解析出来的一条动作。 */
    public static final class Action {
        private final Type type;
        private final String text;
        private final String target;
        private final int seconds;
        private final String inner;
        private final String raw;

        Action(Type type, String text, String target, int seconds, String inner, String raw) {
            this.type = type;
            this.text = text;
            this.target = target;
            this.seconds = seconds;
            this.inner = inner;
            this.raw = raw;
        }

        public Type type() {
            return type;
        }

        /** 动作主体：广播/标题/音效文本、console 命令、msg 文本等。 */
        public String text() {
            return text;
        }

        /** 目标玩家名（{@code msg} / {@code cmd-as}）。 */
        public String target() {
            return target;
        }

        /** 延迟秒数（只有 {@code delay} 有意义）。 */
        public int seconds() {
            return seconds;
        }

        /** 内层动作原文（只有 {@code delay} 有意义）。 */
        public String inner() {
            return inner;
        }

        /** 原始动作文本。 */
        public String raw() {
            return raw;
        }
    }

    /** delay 最多嵌套几层，防止补丁把自己绕成死循环。 */
    private static final int MAX_DELAY_DEPTH = 4;

    private final HotfixPolicy policy;
    /** 插件实例；为 null 时本类只能做校验（单元测试就是这个用法）。 */
    private final LiteBrawlPlugin plugin;

    public HotfixActionRunner(HotfixPolicy policy) {
        this(policy, null);
    }

    public HotfixActionRunner(HotfixPolicy policy, LiteBrawlPlugin plugin) {
        this.policy = policy;
        this.plugin = plugin;
    }

    // ---------------- 解析（纯逻辑） ----------------

    /**
     * 解析一条动作。
     *
     * @return 解析结果；格式不认识返回 null
     */
    public Action parse(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.startsWith("broadcast:")) {
            return new Action(Type.BROADCAST, trimmed.substring("broadcast:".length()).trim(),
                    null, 0, null, trimmed);
        }
        if (trimmed.startsWith("title:")) {
            return new Action(Type.TITLE, trimmed.substring("title:".length()).trim(),
                    null, 0, null, trimmed);
        }
        if (trimmed.startsWith("sound:")) {
            return new Action(Type.SOUND, trimmed.substring("sound:".length()).trim(),
                    null, 0, null, trimmed);
        }
        if (trimmed.startsWith("actionbar:")) {
            return new Action(Type.ACTIONBAR, trimmed.substring("actionbar:".length()).trim(),
                    null, 0, null, trimmed);
        }
        if (trimmed.startsWith("console:")) {
            return new Action(Type.CONSOLE, trimmed.substring("console:".length()).trim(),
                    null, 0, null, trimmed);
        }
        if (trimmed.startsWith("msg:")) {
            // msg:<玩家名|all>:<文本> —— 按第一个冒号切
            String rest = trimmed.substring("msg:".length()).trim();
            int split = rest.indexOf(':');
            if (split <= 0) {
                return null;
            }
            String target = rest.substring(0, split).trim();
            String text = rest.substring(split + 1).trim();
            if (target.isEmpty() || text.isEmpty()) {
                return null;
            }
            return new Action(Type.MSG, text, target, 0, null, trimmed);
        }
        if (trimmed.startsWith("cmd-as:")) {
            // cmd-as:<玩家名>:<命令> —— 按第一个冒号切（命令本身可以带冒号）
            String rest = trimmed.substring("cmd-as:".length()).trim();
            int split = rest.indexOf(':');
            if (split <= 0) {
                return null;
            }
            String target = rest.substring(0, split).trim();
            String command = rest.substring(split + 1).trim();
            if (target.isEmpty() || command.isEmpty()) {
                return null;
            }
            return new Action(Type.CMD_AS, command, target, 0, null, trimmed);
        }
        if (trimmed.startsWith("delay:")) {
            // delay:<秒>:<另一个动作>
            String rest = trimmed.substring("delay:".length()).trim();
            int split = rest.indexOf(':');
            if (split <= 0) {
                return null;
            }
            String secondsText = rest.substring(0, split).trim();
            String inner = rest.substring(split + 1).trim();
            if (inner.isEmpty()) {
                return null;
            }
            int seconds;
            try {
                seconds = Integer.parseInt(secondsText);
            } catch (NumberFormatException ex) {
                return null;
            }
            if (seconds < 0) {
                return null;
            }
            return new Action(Type.DELAY, null, null, seconds, inner, trimmed);
        }
        return null;
    }

    // ---------------- 校验（纯逻辑） ----------------

    /**
     * 校验一整组动作。
     *
     * @return null 表示全部合法；否则是失败原因（会点名是哪一条动作）
     */
    public String validate(List<String> actions) {
        if (actions == null || actions.isEmpty()) {
            return null;
        }
        for (String raw : actions) {
            String error = validateAction(raw, 0);
            if (error != null) {
                return error;
            }
        }
        return null;
    }

    /**
     * 校验单条动作（含 delay 的内层动作）。
     *
     * @return null 表示合法；否则是失败原因
     */
    public String validateAction(String raw) {
        return validateAction(raw, 0);
    }

    private String validateAction(String raw, int depth) {
        Action action = parse(raw);
        if (action == null) {
            return "动作格式无法识别: " + raw;
        }
        switch (action.type()) {
            case BROADCAST:
            case TITLE:
            case SOUND:
            case MSG:
            case ACTIONBAR:
                // A 类通知动作：三个档位都允许
                return null;
            case DELAY:
                if (depth >= MAX_DELAY_DEPTH) {
                    return "delay 嵌套超过 " + MAX_DELAY_DEPTH + " 层: " + action.raw();
                }
                // 内层动作同样要过白名单，否则 delay 就是一个绕过口子
                String inner = validateAction(action.inner(), depth + 1);
                if (inner != null) {
                    return "delay 的内层动作不合法（" + inner + "）: " + action.raw();
                }
                return null;
            case CONSOLE:
                if (!policy.consoleAllowed(action.text())) {
                    return "console 动作不在白名单内: " + action.text();
                }
                return null;
            case CMD_AS:
                if (!policy.playerCommandAllowed(action.text())) {
                    return "cmd-as 动作不被允许: " + action.text();
                }
                return null;
            default:
                return "未知的热更新动作: " + action.raw();
        }
    }

    // ---------------- 执行 ----------------

    /**
     * 执行一条动作（应当已经通过 {@link #validate}）。
     *
     * <p>执行前会再校验一次：策略是运行时配置项，服主中途改了档位，
     * 之前加载的补丁也不该越过新的白名单。</p>
     */
    public void run(String raw) {
        Action action = parse(raw);
        if (action == null) {
            warn("未知的热更新动作: " + raw);
            return;
        }
        if (action.type() == Type.DELAY) {
            schedule(action);
            return;
        }
        if (action.type() == Type.CONSOLE && !policy.consoleAllowed(action.text())) {
            warn("策略已变化，拒绝执行 console 动作: " + action.text());
            return;
        }
        if (action.type() == Type.CMD_AS && !policy.playerCommandAllowed(action.text())) {
            warn("策略已变化，拒绝执行 cmd-as 动作: " + action.text());
            return;
        }
        if (plugin == null) {
            // 没有服务端上下文（单元测试）：只记一笔，不执行
            warn("没有服务端上下文，跳过动作: " + action.raw());
            return;
        }
        try {
            switch (action.type()) {
                case BROADCAST:
                    broadcast(action.text());
                    break;
                case TITLE:
                    title(action.text());
                    break;
                case SOUND:
                    sound(action.text());
                    break;
                case MSG:
                    msg(action.target(), action.text());
                    break;
                case ACTIONBAR:
                    actionbar(action.text());
                    break;
                case CONSOLE:
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), action.text());
                    break;
                case CMD_AS:
                    cmdAs(action.target(), action.text());
                    break;
                default:
                    break;
            }
        } catch (RuntimeException ex) {
            warn("执行动作失败（" + action.raw() + "）：" + ex);
        }
    }

    private void schedule(Action action) {
        if (plugin == null) {
            warn("没有服务端上下文，跳过动作: " + action.raw());
            return;
        }
        // 延迟执行时再校验一次内层动作：策略可能已经变了
        String innerError = validateAction(action.inner(), 1);
        if (innerError != null) {
            warn("策略已变化，拒绝执行延迟动作（" + innerError + "）: " + action.raw());
            return;
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> run(action.inner()), action.seconds() * 20L);
    }

    private void broadcast(String text) {
        Component component = safe(text);
        Bukkit.getConsoleSender().sendMessage(component);
        for (var player : Bukkit.getOnlinePlayers()) {
            player.sendMessage(component);
        }
    }

    private void title(String text) {
        // title:<主标题>|<副标题>
        String[] parts = text.split("\\|", 2);
        Component main = safe(parts[0].trim());
        Component sub = parts.length > 1 ? safe(parts[1].trim()) : Component.empty();
        for (var player : Bukkit.getOnlinePlayers()) {
            player.showTitle(Title.title(main, sub));
        }
    }

    private void sound(String raw) {
        try {
            Sound sound = Sound.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            for (var player : Bukkit.getOnlinePlayers()) {
                player.playSound(player.getLocation(), sound, 1.0F, 1.0F);
            }
        } catch (IllegalArgumentException ex) {
            warn("无效的音效名: " + raw);
        }
    }

    private void msg(String target, String text) {
        Component component = safe(text);
        if ("all".equalsIgnoreCase(target)) {
            for (var player : Bukkit.getOnlinePlayers()) {
                player.sendMessage(component);
            }
            return;
        }
        var player = Bukkit.getPlayerExact(target);
        if (player == null) {
            warn("msg 的目标不在线: " + target);
            return;
        }
        player.sendMessage(component);
    }

    private void actionbar(String text) {
        Component component = safe(text);
        for (var player : Bukkit.getOnlinePlayers()) {
            player.sendActionBar(component);
        }
    }

    /**
     * 解析补丁文本，并剥掉点击事件。
     *
     * <p>MiniMessage 默认支持 {@code <click:run_command:'/op xxx'>}：补丁作者可以把一条
     * 「点我领奖」广播做成点击即执行命令——这等于绕过整个动作面白名单
     * （设计文档 §3.3 排除 {@code tellraw} / {@code title} 命令的理由正是 clickEvent 跑命令）。</p>
     *
     * <p>所以通知类动作一律把组件树里的 click 事件清掉：颜色、粗体这些照常保留。</p>
     */
    private static Component safe(String text) {
        return stripClickEvents(Msg.mini(text));
    }

    /**
     * 递归剥掉组件树里的 click 事件（根节点与所有子节点）。
     */
    public static Component stripClickEvents(Component component) {
        if (component == null) {
            return Component.empty();
        }
        net.kyori.adventure.text.format.Style style = component.style();
        if (style.clickEvent() != null) {
            style = style.clickEvent(null);
        }
        List<Component> children = new ArrayList<>(component.children().size());
        for (Component child : component.children()) {
            children.add(stripClickEvents(child));
        }
        return component.style(style).children(children);
    }

    private void cmdAs(String target, String command) {
        var player = Bukkit.getPlayerExact(target);
        if (player == null) {
            warn("cmd-as 的目标不在线: " + target);
            return;
        }
        // 目标必须是 OP：补丁不该能借普通玩家的身份触发第三方插件的业务逻辑
        if (!player.isOp()) {
            warn("cmd-as 的目标不是 OP，已拒绝: " + target);
            return;
        }
        String normalized = command.startsWith("/") ? command.substring(1) : command;
        Bukkit.dispatchCommand(player, normalized);
    }

    private void warn(String message) {
        if (plugin != null) {
            plugin.getLogger().warning("[热更新] " + message);
        }
    }
}
