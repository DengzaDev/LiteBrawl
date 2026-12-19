package com.example.litebrawl;

import com.litebrawl.extension.ExtensionContext;
import com.litebrawl.extension.LiteBrawlExtension;
import com.litebrawl.util.Msg;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.util.List;

/** 最小但完整的扩展示例：配置文件、监听器和命令。 */
public final class ExampleExtension implements LiteBrawlExtension, Listener,
        CommandExecutor, TabCompleter {

    private ExtensionContext context;

    @Override
    public void onEnable(ExtensionContext context) {
        this.context = context;
        context.config().addDefault("welcome", true);
        context.config().options().copyDefaults(true);
        context.saveConfig();
        context.registerListener(this);
        context.registerCommand(
                "lbexample",
                "LiteBrawl 扩展示例命令",
                "/lbexample",
                List.of("lbe"),
                this,
                this);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (context.config().getBoolean("welcome", true)) {
            Msg.send(event.getPlayer(), "<gold>[Example]</gold> <gray>扩展已启用。</gray>");
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = sender instanceof Player player ? player.getName() : sender.getName();
        Msg.send(sender, "<gold>[Example]</gold> <white>你好，%name%</white>",
                "name", name);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command,
                                      String alias, String[] args) {
        return List.of("hello", "status");
    }
}
