package com.litebrawl.hotfix;

import com.litebrawl.util.Msg;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 动作面白名单。
 *
 * <p>覆盖设计文档 §8.3 的用例 19–29：{@code console:} 的 5 条白名单逐条通过与拒绝、
 * {@code cmd-as:} 默认关、内层动作同样过白名单、未知动作前缀拒绝、冒号切分。</p>
 */
class HotfixActionTest {

    private static HotfixPolicy policy(HotfixPolicy.Level level, boolean allowPlayerCommands) {
        YamlConfiguration config = new YamlConfiguration();
        config.set("hotfix.level", level.name().toLowerCase(Locale.ROOT));
        config.set("hotfix.allow-player-commands", allowPlayerCommands);
        return HotfixPolicy.from(config, Path.of("build", "hotfix-action-test"));
    }

    private static HotfixActionRunner balanced() {
        return new HotfixActionRunner(policy(HotfixPolicy.Level.BALANCED, false));
    }

    // ---------------- console 白名单：逐条通过 ----------------

    @Test
    @DisplayName("console 白名单里的 5 条命令按设计通过")
    void allowedConsoleCommandsPass() {
        HotfixActionRunner runner = balanced();
        for (String action : List.of(
                "console:say hotfix applied",
                "console:time set day",
                "console:time set night",
                "console:time set noon",
                "console:time set midnight",
                "console:weather clear",
                "console:weather rain",
                "console:weather thunder",
                "console:difficulty peaceful",
                "console:difficulty easy",
                "console:difficulty normal",
                "console:difficulty hard",
                "console:gamerule doFireTick false",
                "console:gamerule doDaylightCycle true",
                "console:gamerule doMobSpawning false",
                "console:gamerule naturalRegeneration true",
                "console:gamerule keepInventory true",
                "console:gamerule showDeathMessages false",
                "console:gamerule doImmediateRespawn true",
                "console:gamerule announceAdvancements false",
                "console:gamerule doTileDrops false",
                "console:gamerule doMobLoot false",
                "console:gamerule mobGriefing false",
                "console:gamerule doWeatherCycle true")) {
            assertNull(runner.validateAction(action), "应当放行: " + action);
        }
    }

    // ---------------- console 白名单：逐条拒绝 ----------------

    @Test
    @DisplayName("console 白名单外的命令一律拒绝")
    void deniedConsoleCommandsAreRejected() {
        HotfixActionRunner runner = balanced();
        for (String action : List.of(
                "console:op someone",
                "console:deop someone",
                "console:stop",
                "console:reload",
                "console:execute as @a run say hi",
                "console:function foo:bar",
                "console:summon zombie",
                "console:setblock ~ ~ ~ stone",
                "console:fill ~ ~ ~ ~ ~ ~ stone",
                "console:clone ~ ~ ~ ~ ~ ~ ~ ~ ~ ~ stone",
                "console:tp someone 0 0 0",
                "console:teleport someone 0 0 0",
                "console:clear someone",
                "console:kill someone",
                "console:give someone stone",
                "console:whitelist add someone",
                "console:ban someone",
                "console:pardon someone",
                "console:ban-ip 1.2.3.4",
                "console:kick someone",
                "console:tellraw @a {\"text\":\"hi\"}",
                "console:title @a title hi",
                "console:scoreboard players set x y",
                "console:tag @a add x",
                "console:spawnpoint set 0 0 0",
                "console:ride someone",
                "console:spreadplayers 0 0 1 2",
                "console:tick freeze")) {
            assertNotNull(runner.validateAction(action), "应当拒绝: " + action);
        }
    }

    @Test
    @DisplayName("console 参数形态不对也拒绝")
    void wrongArgumentShapeIsRejected() {
        HotfixActionRunner runner = balanced();
        for (String action : List.of(
                "console:time set 1000",
                "console:time set sunrise",
                "console:weather snow",
                "console:difficulty creative",
                "console:gamerule commandBlockOutput true",
                "console:gamerule doFireTick maybe",
                "console:gamerule doFireTick",
                "console:gamerule",
                "console:time set day extra",
                "console:saytime hello")) {
            assertNotNull(runner.validateAction(action), "应当拒绝: " + action);
        }
    }

    // ---------------- 档位差异 ----------------

    @Test
    @DisplayName("strict 档禁止任何 console 动作")
    void strictRejectsEveryConsoleAction() {
        HotfixActionRunner runner = new HotfixActionRunner(policy(HotfixPolicy.Level.STRICT, false));
        assertNotNull(runner.validateAction("console:say hello"));
        assertNotNull(runner.validateAction("console:time set day"));
    }

    @Test
    @DisplayName("permissive 档放行任意 console 动作（原版行为）")
    void permissiveAllowsEveryConsoleAction() {
        HotfixActionRunner runner = new HotfixActionRunner(policy(HotfixPolicy.Level.PERMISSIVE, false));
        assertNull(runner.validateAction("console:op someone"));
        assertNull(runner.validateAction("console:stop"));
        assertNull(runner.validateAction("console:execute as @a run say hi"));
    }

    @Test
    @DisplayName("通知类动作三个档位都允许")
    void notificationActionsAreAlwaysAllowed() {
        for (HotfixPolicy.Level level : HotfixPolicy.Level.values()) {
            HotfixActionRunner runner = new HotfixActionRunner(policy(level, false));
            assertNull(runner.validateAction("broadcast:<gold>hi</gold>"));
            assertNull(runner.validateAction("title:主标题|副标题"));
            assertNull(runner.validateAction("sound:ENTITY_PLAYER_LEVELUP"));
            assertNull(runner.validateAction("msg:Steve:你好"));
            assertNull(runner.validateAction("msg:all:大家好"));
            assertNull(runner.validateAction("actionbar:状态栏"));
        }
    }

    // ---------------- cmd-as ----------------

    @Test
    @DisplayName("cmd-as 默认拒绝")
    void playerCommandIsDeniedByDefault() {
        HotfixActionRunner runner = balanced();
        assertNotNull(runner.validateAction("cmd-as:Steve:lb status"));
        assertNotNull(runner.validateAction("cmd-as:Steve:/lb status"));
    }

    @Test
    @DisplayName("cmd-as 打开后只放行 LiteBrawl 自己的白名单子命令")
    void playerCommandWhitelist() {
        HotfixActionRunner runner = new HotfixActionRunner(policy(HotfixPolicy.Level.BALANCED, true));
        assertNull(runner.validateAction("cmd-as:Steve:lb status"));
        assertNull(runner.validateAction("cmd-as:Steve:/lb reload"));
        assertNull(runner.validateAction("cmd-as:Steve:maps list"));
        // 第三方插件命令
        assertNotNull(runner.validateAction("cmd-as:Steve:essentials:home"));
        assertNotNull(runner.validateAction("cmd-as:Steve:plugins:reload"));
        // 白名单子命令带参数（改资产 / 改倍率）同样拒绝
        assertNotNull(runner.validateAction("cmd-as:Steve:lb coins give Steve 999999"));
        assertNotNull(runner.validateAction("cmd-as:Steve:lb boost start both 3600 10"));
        // 白名单之外的自家子命令
        assertNotNull(runner.validateAction("cmd-as:Steve:lb lang"));
    }

    @Test
    @DisplayName("strict 档禁止 cmd-as，permissive 档放行")
    void playerCommandByLevel() {
        assertNotNull(new HotfixActionRunner(policy(HotfixPolicy.Level.STRICT, true))
                .validateAction("cmd-as:Steve:lb status"));
        assertNull(new HotfixActionRunner(policy(HotfixPolicy.Level.PERMISSIVE, false))
                .validateAction("cmd-as:Steve:whatever"));
    }

    // ---------------- delay ----------------

    @Test
    @DisplayName("delay 的内层动作同样要过白名单")
    void delayInnerActionIsAlsoChecked() {
        HotfixActionRunner runner = balanced();
        assertNotNull(runner.validateAction("delay:5:console:op x"),
                "delay 不能成为绕过动作面的口子");
        assertNotNull(runner.validateAction("delay:5:delay:5:console:stop"));
        assertNull(runner.validateAction("delay:5:broadcast:hi"));
        assertNull(runner.validateAction("delay:5:console:say hi"));
    }

    @Test
    @DisplayName("delay 嵌套过深被拒绝")
    void deeplyNestedDelayIsRejected() {
        HotfixActionRunner runner = balanced();
        assertNotNull(runner.validateAction("delay:1:delay:1:delay:1:delay:1:delay:1:broadcast:hi"));
    }

    // ---------------- 解析 ----------------

    @Test
    @DisplayName("未知动作前缀 → 拒绝")
    void unknownActionPrefixIsRejected() {
        HotfixActionRunner runner = balanced();
        assertNotNull(runner.validateAction("exec:rm -rf /"));
        assertNotNull(runner.validateAction("run:whatever"));
        assertNotNull(runner.validateAction("console"));
        assertNotNull(runner.validateAction(""));
    }

    @Test
    @DisplayName("msg 按第一个冒号切分")
    void msgSplitsOnFirstColon() {
        HotfixActionRunner runner = balanced();
        HotfixActionRunner.Action action = runner.parse("msg:Steve:时间:到了，快来");
        assertNotNull(action);
        assertEquals(HotfixActionRunner.Type.MSG, action.type());
        assertEquals("Steve", action.target());
        assertEquals("时间:到了，快来", action.text());
    }

    @Test
    @DisplayName("cmd-as 按第一个冒号切分")
    void cmdAsSplitsOnFirstColon() {
        HotfixActionRunner runner = balanced();
        HotfixActionRunner.Action action = runner.parse("cmd-as:Steve:lb status");
        assertNotNull(action);
        assertEquals(HotfixActionRunner.Type.CMD_AS, action.type());
        assertEquals("Steve", action.target());
        assertEquals("lb status", action.text());
    }

    @Test
    @DisplayName("delay 拆成秒数与内层动作")
    void delayIsParsed() {
        HotfixActionRunner runner = balanced();
        HotfixActionRunner.Action action = runner.parse("delay:30:broadcast:hi");
        assertNotNull(action);
        assertEquals(HotfixActionRunner.Type.DELAY, action.type());
        assertEquals(30, action.seconds());
        assertEquals("broadcast:hi", action.inner());
    }

    @Test
    @DisplayName("格式不对的动作解析为 null")
    void malformedActionsParseToNull() {
        HotfixActionRunner runner = balanced();
        assertNull(runner.parse("msg:没有冒号"));
        assertNull(runner.parse("cmd-as:没有冒号"));
        assertNull(runner.parse("delay:abc:broadcast:hi"));
        assertNull(runner.parse("delay:5:"));
        assertNull(runner.parse(null));
        assertNull(runner.parse("   "));
    }

    @Test
    @DisplayName("整组动作里有一条不合法就整组不合法")
    void groupValidationReportsTheOffendingAction() {
        HotfixActionRunner runner = balanced();
        String error = runner.validate(List.of("broadcast:hi", "console:op someone"));
        assertNotNull(error);
        assertTrue(error.contains("console"), "错误信息应点名出问题的动作，实际: " + error);
        assertNull(runner.validate(List.of("broadcast:hi", "title:a|b", "delay:1:msg:all:yo")));
    }

    // ---------------- MiniMessage 点击事件 ----------------

    @Test
    @DisplayName("通知类动作里的 click 事件被剥掉（不能点一下就跑命令）")
    void clickEventsAreStripped() {
        // MiniMessage 默认会把 <click:run_command:'/op x'> 解析成真的点击事件，
        // 那等于绕过整个动作面白名单（设计 §3.3 排除 tellraw / title 的理由正是这个）
        net.kyori.adventure.text.Component raw =
                Msg.mini("<click:run_command:'/op attacker'>点我领奖</click>");
        assertTrue(hasClick(raw), "前提：MiniMessage 确实会解析出 click 事件");

        net.kyori.adventure.text.Component stripped =
                HotfixActionRunner.stripClickEvents(raw);
        assertFalse(hasClick(stripped), "剥除后不能还剩 click 事件");
    }

    @Test
    @DisplayName("嵌套在样式里的 click 事件也被剥掉")
    void nestedClickEventsAreStripped() {
        net.kyori.adventure.text.Component raw =
                Msg.mini("<bold>前<click:run_command:'/op x'>中</click>后</bold>");
        assertTrue(hasClick(raw));
        assertFalse(hasClick(HotfixActionRunner.stripClickEvents(raw)));
    }

    @Test
    @DisplayName("普通文本不受影响")
    void plainTextIsUntouched() {
        net.kyori.adventure.text.Component raw = Msg.mini("<gold>普通广播</gold>");
        assertFalse(hasClick(raw));
        assertFalse(hasClick(HotfixActionRunner.stripClickEvents(raw)));
    }

    /** 组件树里还有没有 click 事件。 */
    private static boolean hasClick(net.kyori.adventure.text.Component component) {
        if (component.style().clickEvent() != null) {
            return true;
        }
        for (net.kyori.adventure.text.Component child : component.children()) {
            if (hasClick(child)) {
                return true;
            }
        }
        return false;
    }
}
