# LiteBrawl 扩展开发完整指南

本文档说明如何为 LiteBrawl 编写、构建、安装和调试本地扩展 JAR。

适用环境：

- LiteBrawl 1.1.6 及以上
- 扩展 API：`1`
- Paper 1.21.1
- Java 21

标准版和 Custom 版使用同一套扩展 API。二者的数据目录和主命令不同，代码层面没有额外差异。

---

## 1. 扩展是什么

LiteBrawl 扩展是一个本地 JAR，不需要 `plugin.yml`，也不会被当成独立的 Bukkit 插件加载。

扩展由 LiteBrawl 的 `ExtensionManager` 加载，入口类实现：

```java
com.litebrawl.extension.LiteBrawlExtension
```

JAR 根目录必须包含：

```text
litebrawl-extension.yml
```

扩展可以：

- 监听任意 Bukkit/Paper 事件和 LiteBrawl 公开事件
- 注册顶层 Paper 命令、别名、权限和 Tab 补全
- 保存自己的配置文件和其他数据
- 使用同步、延迟和异步调度器
- 调用 `ExtensionContext.plugin()` 暴露的 LiteBrawl 服务

扩展不是安全沙箱。扩展代码拥有与服务端插件相同的 JVM 权限，只应安装完全可信的 JAR。

---

## 2. 最小目录结构

推荐使用 Maven 管理依赖：

```text
my-extension/
├── pom.xml
└── src/
    └── main/
        ├── java/
        │   └── com/example/lbtools/ExampleToolsExtension.java
        └── resources/
            ├── litebrawl-extension.yml
            └── config.yml
```

打包后的 JAR 至少应包含：

```text
litebrawl-extension.yml
com/example/lbtools/ExampleToolsExtension.class
```

扩展自己的依赖可以放进 JAR，但不要重新打包 Paper API 或 LiteBrawl API。

---

## 3. 清单文件 `litebrawl-extension.yml`

清单必须位于 JAR 根目录，使用 UTF-8 编码，大小不能超过 1 MB。

示例：

```yaml
id: example-tools
name: Example Tools
version: 1.0.0
api: 1
main: com.example.lbtools.ExampleToolsExtension
description: LiteBrawl 扩展示例
authors:
  - YourName
```

字段说明：

| 字段 | 必填 | 规则 | 默认值 |
|---|---|---|---|
| `id` | 是 | 小写字母开头，只含 `a-z`、`0-9`、`_`、`-`，长度 2-48 | 无 |
| `name` | 否 | 长度 1-64 | 等于 `id` |
| `version` | 否 | 长度 1-32，建议使用语义化版本 | `1.0.0` |
| `api` | 否 | 当前只能是 `1` | `1` |
| `main` | 是 | 合法 Java 完整类名，类必须来自扩展 JAR 本身 | 无 |
| `description` | 否 | 最多 256 个字符 | 空字符串 |
| `authors` | 否 | 字符串列表，最多保留 16 个非空作者 | 空列表 |

注意事项：

- `id` 同时决定扩展的数据目录和重复检测，必须全局唯一。
- 不要写 `main: /com/example/Main`、`.Main` 或文件路径，必须是 Java 完整类名。
- 一个 JAR 只能声明一个入口类。
- 加载器会忽略清单中的未知字段，不要依赖未知字段实现功能。

---

## 4. 入口类契约

入口类必须同时满足：

1. 实现 `com.litebrawl.extension.LiteBrawlExtension`
2. 是 `public` 类
3. 提供 `public` 无参构造器
4. 由扩展自己的 ClassLoader 加载，不能复用 LiteBrawl 或其他 JAR 中的类
5. 不要继承 `JavaPlugin`

接口定义：

```java
public interface LiteBrawlExtension {
    void onEnable(ExtensionContext context) throws Exception;

    default void onDisable() {
    }
}
```

生命周期：

1. 加载器校验 JAR、清单、大小和重复 `id`
2. 创建扩展 ClassLoader
3. 加载并实例化 `main`
4. 调用 `onEnable(context)`
5. 扩展运行
6. 卸载、重载或关闭服务器时调用 `onDisable()`
7. 自动注销监听器、停用命令、关闭 ClassLoader

如果 `onEnable` 抛出异常，加载器会：

- 调用该实例的 `onDisable()`，清理已经初始化的资源
- 注销通过 `ExtensionContext` 注册的监听器
- 停用通过 `ExtensionContext` 注册的命令
- 关闭 ClassLoader
- 拒绝本次加载

仍然建议在 `onDisable()` 中判空所有字段，因为 `onEnable` 可能只执行了一部分。

---

## 5. `ExtensionContext` API

`ExtensionContext` 是 LiteBrawl 提供给扩展的受控入口，由加载器创建，不要自行实例化。

### 5.1 基本信息

```java
String extensionId();
LiteBrawlPlugin plugin();
File dataFolder();
Logger logger();
```

- `extensionId()` 返回清单中的 `id`
- `dataFolder()` 返回扩展独立目录；目录不存在时会自动创建
- `logger()` 返回 LiteBrawl 的日志记录器，建议日志以扩展 ID 开头
- `plugin()` 返回 `LiteBrawlPlugin`，可访问更多公开服务

数据目录：

```text
标准版：plugins/LiteBrawl/extensions/<id>/
Custom 版：plugins/LiteBrawl-Custom/extensions/<id>/
```

### 5.2 配置

```java
FileConfiguration config();
boolean saveConfig();
```

行为：

- `config()` 读取 `<dataFolder>/config.yml`
- 文件不存在时返回一个空的 `YamlConfiguration`
- 仅调用 `config()` 不会在磁盘创建文件
- 修改后调用 `saveConfig()` 才会写入 `<dataFolder>/config.yml`
- 扩展配置不会被 `/lb reload` 或 `/lbc reload` 自动重新读取
- 需要热重载时，由扩展自己的命令对 `context.config()` 调用 `load(file)`；不要随意替换内部缓存对象，否则 `context.saveConfig()` 仍会保存旧对象

读取 JAR 内置默认配置时，可以用：

```java
try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
    if (in != null) {
        YamlConfiguration defaults = YamlConfiguration.loadConfiguration(
                new InputStreamReader(in, StandardCharsets.UTF_8));
        context.config().setDefaults(defaults);
        context.config().options().copyDefaults(true);
        context.saveConfig();
    }
}
```

### 5.3 监听器

```java
void registerListener(Listener listener);
```

- 使用标准 Bukkit `Listener` 和 `@EventHandler`
- 监听器绑定到 LiteBrawl 插件
- 扩展卸载时会自动调用 `HandlerList.unregisterAll(listener)`
- 不要重复注册同一个监听器，否则同一个事件可能触发多次
- 需要临时停止监听的，可以在 `onDisable` 中设置自己的停用标志

### 5.4 命令

```java
void registerCommand(
        String name,
        String description,
        String usage,
        List<String> aliases,
        CommandExecutor executor,
        TabCompleter tabCompleter);

void registerCommand(
        String name,
        String description,
        String usage,
        List<String> aliases,
        String permission,
        CommandExecutor executor,
        TabCompleter tabCompleter);
```

规则：

- 注册的是顶层命令
- 命令名只能包含 `a-z`、`0-9`、`_`、`-`，长度 1-32
- 不要传入 `/`，应写 `"lbtools"`，不是 `"/lbtools"`
- 命令名会转为小写
- 别名会转小写、过滤非法值、去重，最多保留 8 个
- `executor` 不能为 `null`
- `permission` 为 `null` 时所有玩家可用
- 指定权限时，权限名必须由权限插件、服务端配置或其他权限系统授予
- 不要占用 LiteBrawl 已有根命令，例如 `litebrawl`、`lb`、`maps`、`shop`
- 两个扩展不能注册同一个主命令名
- 如果命令名或别名已被其他插件注册，Paper 可能拒绝注册并在控制台告警

命令卸载行为：

- 卸载后命令会显示“该扩展命令当前未启用”
- 重新加载同一扩展时，命令桥接会重新绑定执行器，不需要重启
- Paper 顶层命令树中的节点不会在卸载时移除；要彻底移除命令，需要重启服务器

### 5.5 调度器

```java
void runSync(Runnable task);
void runSyncLater(long delayTicks, Runnable task);
void runAsync(Runnable task);
```

- `runSync` 在下一 tick 主线程执行，不会在当前调用栈立即执行
- `runSyncLater` 在指定 tick 后执行；负值按 0 处理
- `runAsync` 在异步线程执行
- 扩展没有内置周期任务取消器；需要使用 `BukkitScheduler.runTaskTimer` 时，自己保存 `BukkitTask` 并在 `onDisable()` 中取消
- 异步线程中禁止直接操作 Bukkit 实体、背包、方块、GUI、事件和命令 API
- 异步计算完成后，用 `context.runSync(...)` 回到主线程应用结果

周期任务示例：

```java
private BukkitTask cleanupTask;

@Override
public void onEnable(ExtensionContext context) {
    this.context = context;
    cleanupTask = context.plugin().getServer().getScheduler().runTaskTimer(
            context.plugin(),
            this::cleanupExpiredData,
            20L * 30L,
            20L * 30L);
}

@Override
public void onDisable() {
    if (cleanupTask != null) {
        cleanupTask.cancel();
        cleanupTask = null;
    }
}
```

---

## 6. 完整扩展示例

`src/main/resources/litebrawl-extension.yml`：

```yaml
id: example-tools
name: Example Tools
version: 1.0.0
api: 1
main: com.example.lbtools.ExampleToolsExtension
description: 命令、监听器和配置的完整示例
authors:
  - YourName
```

`src/main/resources/config.yml`：

```yaml
welcome: true
message: "<gold>[Example]</gold> <gray>欢迎，%player%</gray>"
```

`src/main/java/com/example/lbtools/ExampleToolsExtension.java`：

```java
package com.example.lbtools;

import com.litebrawl.extension.ExtensionContext;
import com.litebrawl.extension.LiteBrawlExtension;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

public final class ExampleToolsExtension implements LiteBrawlExtension, Listener,
        CommandExecutor, TabCompleter {

    private ExtensionContext context;
    private FileConfiguration config;

    @Override
    public void onEnable(ExtensionContext context) throws Exception {
        this.context = context;
        File configFile = new File(context.dataFolder(), "config.yml");
        this.config = context.config();

        if (!configFile.exists()) {
            try (InputStream input = getClass().getResourceAsStream("/config.yml")) {
                if (input != null) {
                    YamlConfiguration defaults = YamlConfiguration.loadConfiguration(
                            new InputStreamReader(input, StandardCharsets.UTF_8));
                    config.setDefaults(defaults);
                    config.options().copyDefaults(true);
                }
            }
            context.saveConfig();
        }

        context.registerListener(this);
        context.registerCommand(
                "lbtools",
                "Example Tools 命令",
                "/lbtools status",
                List.of("lbt"),
                this,
                this);

        context.logger().info("示例扩展已启用");
    }

    @Override
    public void onDisable() {
        if (context != null) {
            context.saveConfig();
        }
        context = null;
        config = null;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (context == null || config == null) {
            return;
        }
        if (config.getBoolean("welcome", true)) {
            Msg.send(event.getPlayer(),
                    config.getString("message", "<gray>欢迎 %player%</gray>"),
                    "player", event.getPlayer().getName());
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command,
                             String label, String[] args) {
        if (context == null) {
            Msg.send(sender, "<red>扩展当前未启用。</red>");
            return true;
        }
        if (args.length != 1 || !args[0].equalsIgnoreCase("status")) {
            Msg.send(sender, "<yellow>用法：/%label% status</yellow>",
                    "label", label);
            return true;
        }
        long playing = Bukkit.getOnlinePlayers().stream()
                .filter(context.plugin().game()::isPlaying)
                .count();
        Msg.send(sender,
                "<green>Example Tools 正常运行</green> <dark_gray>·</dark_gray> "
                        + "<gray>战场人数：<white>%count%</white></gray>",
                "count", String.valueOf(playing));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command,
                                      String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return List.of("status").stream()
                    .filter(value -> value.startsWith(prefix))
                    .toList();
        }
        return List.of();
    }
}
```

这个示例覆盖了：

- JAR 内置默认配置和玩家数据目录配置
- 扩展卸载时保存配置
- Bukkit 事件监听器
- 顶层命令与 Tab 补全
- 调用 `context.plugin().game()` 查询 LiteBrawl 状态
- 使用 MiniMessage 发送中文提示

---

## 7. 依赖与构建

### 7.1 把本机 LiteBrawl 安装到 Maven 本地仓库

扩展用到的 Bukkit/Paper 类型不包含在 LiteBrawl JAR 中，编译时还必须提供 Paper API 依赖。

先安装本机 LiteBrawl JAR：

```bash
mvn install:install-file \
  -Dfile=/path/to/LiteBrawl-1.1.6-Release.jar \
  -DgroupId=com.litebrawl \
  -DartifactId=litebrawl \
  -Dversion=1.1.6-Release \
  -Dpackaging=jar
```

Custom 版源码和 API 相同。调试 Custom 专属内部行为时，也可以把 Custom JAR 用另一个版本号安装到本地仓库，但公共扩展 API 不需要这样做。

### 7.2 推荐的 `pom.xml`

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0
         https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <groupId>com.example</groupId>
    <artifactId>lbtools</artifactId>
    <version>1.0.0</version>
    <packaging>jar</packaging>

    <properties>
        <maven.compiler.release>21</maven.compiler.release>
        <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
    </properties>

    <repositories>
        <repository>
            <id>papermc</id>
            <url>https://repo.papermc.io/repository/maven-public/</url>
        </repository>
    </repositories>

    <dependencies>
        <dependency>
            <groupId>com.litebrawl</groupId>
            <artifactId>litebrawl</artifactId>
            <version>1.1.6-Release</version>
            <scope>provided</scope>
        </dependency>
        <dependency>
            <groupId>io.papermc.paper</groupId>
            <artifactId>paper-api</artifactId>
            <version>1.21.1-R0.1-SNAPSHOT</version>
            <scope>provided</scope>
        </dependency>
    </dependencies>

    <build>
        <finalName>lbtools-${project.version}</finalName>
        <plugins>
            <plugin>
                <groupId>org.apache.maven.plugins</groupId>
                <artifactId>maven-compiler-plugin</artifactId>
                <version>3.13.0</version>
            </plugin>
            <plugin>
                <groupId>org.apache.maven.plugins</groupId>
                <artifactId>maven-shade-plugin</artifactId>
                <version>3.6.0</version>
                <executions>
                    <execution>
                        <phase>package</phase>
                        <goals>
                            <goal>shade</goal>
                        </goals>
                        <configuration>
                            <createDependencyReducedPom>false</createDependencyReducedPom>
                            <filters>
                                <filter>
                                    <artifact>*:*</artifact>
                                    <excludes>
                                        <exclude>META-INF/*.SF</exclude>
                                        <exclude>META-INF/*.DSA</exclude>
                                        <exclude>META-INF/*.RSA</exclude>
                                    </excludes>
                                </filter>
                            </filters>
                        </configuration>
                    </execution>
                </executions>
            </plugin>
        </plugins>
    </build>
</project>
```

执行：

```bash
mvn -B clean package
```

产物：

```text
target/lbtools-1.0.0.jar
```

检查 JAR 根目录：

```bash
jar tf target/lbtools-1.0.0.jar
```

必须能看到：

```text
litebrawl-extension.yml
com/example/lbtools/ExampleToolsExtension.class
```

### 7.3 外部依赖规则

- LiteBrawl API 和 Paper API 使用 `provided`，不要打进扩展 JAR
- 如果用到其他插件 API，同样使用 `provided`，并在 `onEnable` 中检查该插件是否存在
- 纯 Java 工具库可以正常打进扩展 JAR
- 不要打包 `org.bukkit.*`、`io.papermc.paper.*`、`com.litebrawl.extension.*`
- 同一个第三方库被多个扩展或服务端插件重复加载，可能造成类型转换异常
- LiteBrawl 不自动解析扩展之间的依赖，也不保证扩展加载顺序
- `loadAllFromDisk()` 按文件名不区分大小写排序加载；不要依赖字母顺序完成跨扩展初始化

---

## 8. 配置与数据存储

每个扩展只应写入自己的 `context.dataFolder()`。

推荐文件：

```text
<dataFolder>/config.yml    普通用户配置
<dataFolder>/data.yml      扩展运行数据
<dataFolder>/cache.json    可选缓存
```

原则：

- 不要直接修改 LiteBrawl 的 `config.yml`、`features.yml`、数据库或玩家档案
- 不要在异步线程修改文件后直接调用 Bukkit API
- 配置键使用明确分组和版本号，例如 `config-version: 1`
- 缺省值必须写在代码或 JAR 内置默认配置中
- 新版本只添加缺失键，不要覆盖用户已修改的值
- 扩展命令重载配置时，重新读取文件并重新计算缓存

---

## 9. 事件开发

### 9.1 Bukkit/Paper 事件

入口类或单独的类实现 `org.bukkit.event.Listener`：

```java
@EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
public void onPlayerJoin(PlayerJoinEvent event) {
    // 在 LiteBrawl 主线程处理
}
```

然后在 `onEnable` 中调用：

```java
context.registerListener(this);
```

注意事项：

- 事件处理必须快速返回，重计算交给异步任务
- 修改游戏状态时确保回到主线程
- 不要依赖其他插件的监听器执行顺序
- 扩展卸载后不要把监听器实例保存在静态字段中

### 9.2 LiteBrawl 公开集成事件

稳定事件位于 `com.litebrawl.api.event`。

| 事件 | 时机 | 可取消 | 常用字段 |
|---|---|---|---|
| `LiteBrawlJoinEvent` | 玩家开始进入战场之前 | 是 | `getPlayer()`、`getMap()` |
| `LiteBrawlPurchaseEvent` | 扣硬币之前 | 是 | `getPlayer()`、`getItem()` |
| `LiteBrawlKillEvent` | 死亡结算完成之后 | 否 | `getKiller()`、`getVictim()`、`getCoins()`、`getExperience()`、`getBounty()`、`getAssistants()` |
| `LiteBrawlMapSwitchEvent` | 当前地图切换后、玩家被送往新地图前 | 否 | `getPreviousMapId()`、`getNewMapId()` |

所有事件都继承 `LiteBrawlEvent`，可以通过 `event.getPlugin()` 获取插件实例。

取消入场示例：

```java
@EventHandler
public void onLiteBrawlJoin(LiteBrawlJoinEvent event) {
    if (shouldBlock(event.getPlayer())) {
        event.setCancelled(true);
    }
}
```

取消购买后，LiteBrawl 不会扣除硬币，也不会发放商品。

---

## 10. 命令开发

命令名称、别名和权限示例：

```java
context.registerCommand(
        "lbtools",
        "Example Tools 命令",
        "/lbtools status",
        List.of("lbt"),
        "lbtools.use",
        this,
        this);
```

命令执行器示例：

```java
@Override
public boolean onCommand(CommandSender sender, Command command,
                         String label, String[] args) {
    if (args.length == 0) {
        Msg.send(sender, "<yellow>用法：/%label% status</yellow>", "label", label);
        return true;
    }

    if (args[0].equalsIgnoreCase("status")) {
        Msg.send(sender, "<green>运行正常</green>");
        return true;
    }

    return false;
}
```

规则：

- 建议命令处理完成后返回 `true`
- 扩展命令桥接不会根据返回值自动打印用法，需要自己发送用法提示
- 控制台和玩家都会进入同一个 `CommandExecutor`
- 玩家专属功能必须先判断 `sender instanceof Player`
- Tab 补全返回 `null` 会被当成空列表
- 只有公开命令才把 `permission` 设为 `null`；管理命令应指定权限
- 扩展不能通过 `ExtensionContext` 注册嵌套 Brigadier 参数树；子命令在标准 `onCommand` 中自行解析

---

## 11. 调用 LiteBrawl 服务

`context.plugin()` 返回 `LiteBrawlPlugin`。常用公开入口包括：

```java
plugin.settings()
plugin.features()
plugin.profiles()
plugin.maps()
plugin.game()
plugin.shop()
plugin.cosmeticShop()
plugin.cosmetics()
plugin.messages()
plugin.sidebar()
plugin.tab()
plugin.boards()
plugin.bots()
plugin.bounty()
plugin.rotation()
plugin.teams()
plugin.storage()
```

示例：

```java
LiteBrawlPlugin lb = context.plugin();

boolean playing = lb.game().isPlaying(player);
long coins = lb.profiles().get(player).getCoins();
String locale = lb.messages().code(player);
```

调用约束：

- 玩家数据未成功加载时，不要读写该玩家的档案
- 修改 `Profile` 后应调用 `lb.profiles().saveAsync(profile)` 让 LiteBrawl 处理异步保存
- 不要直接访问 SQLite/MySQL 连接，也不要绕过 `ProfileService`
- Bukkit 玩家、实体、背包、方块和 GUI 操作必须在主线程
- 只有 `com.litebrawl.extension` 和 `com.litebrawl.api.*` 是扩展兼容承诺；其他内部包可能随版本变化
- 扩展必须针对明确的 LiteBrawl 版本编译和测试；升级 LiteBrawl 后重新编译并验证

在 LiteBrawl 公开事件和公开服务之外，不建议通过反射读取私有字段、替换内部类或修改内部集合。

---

## 12. 加载、卸载和重载

### 12.1 开启扩展系统

`plugins/<数据目录>/features.yml`：

```yaml
features:
  extensions-enabled: true
  extensions-load-on-start: true
```

含义：

- `extensions-enabled: false`：完全禁止加载和管理扩展
- `extensions-load-on-start: false`：服务器启动时不自动扫描目录，但管理员仍可手动 `/lb extension load`

修改后执行 `/lb reload` 或 `/lbc reload`。

### 12.2 管理命令

标准版：

```text
/lb extension list
/lb extension load <文件名.jar>
/lb extension unload <id>
/lb extension reload <id>
/lb extension info <id>
```

Custom 版：

```text
/lbc extension list
/lbc extension load <文件名.jar>
/lbc extension unload <id>
/lbc extension reload <id>
/lbc extension info <id>
```

管理权限：

```text
litebrawl.extension
```

默认只有 OP 拥有该权限。

### 12.3 加载流程

`load` 会依次执行：

1. 检查扩展系统开关
2. 检查文件名，拒绝路径穿越和子目录
3. 拒绝符号链接
4. 检查 JAR 大小和展开大小
5. 检查 class 数量
6. 读取并解析 `litebrawl-extension.yml`
7. 检查重复 `id`
8. 计算并记录 SHA-256
9. 创建 ClassLoader
10. 校验入口类的归属、接口、可见性和无参构造器
11. 调用 `onEnable`

### 12.4 卸载流程

`unload` 会依次执行：

1. 调用扩展的 `onDisable()`
2. 自动注销该扩展通过 `ExtensionContext` 注册的所有监听器
3. 停用该扩展注册的命令
4. 关闭扩展 ClassLoader

不会自动完成的事情：

- 不会取消你直接通过 `BukkitScheduler` 创建的周期任务
- 不会中断你自行创建的线程、线程池、Netty 客户端或定时器
- 不会清理你保存在静态字段中的对象
- 不会从 Paper 命令树中立即删除命令节点

这些资源都必须在 `onDisable()` 中手动释放。

### 12.5 重载流程

`reload <id>` 等价于：

```text
unload <id> -> 重新加载原文件名
```

重载后：

- 监听器会重新注册
- 命令执行器和 Tab 补全器会重新绑定
- 配置会从磁盘重新读取
- 扩展自身静态状态不会自动重置
- 如果扩展启动了自己创建的线程，重载还可能造成旧线程继续运行

---

## 13. 安全限制

加载器强制执行：

| 项目 | 上限或规则 |
|---|---|
| 单个 JAR | 64 MiB |
| JAR 解压总量 | 256 MiB |
| `.class` 文件数 | 4000 |
| 清单大小 | 1 MiB |
| 入口类 | 必须 `public`、实现接口、位于扩展 JAR 自身 |
| 无参构造器 | 必须 `public` |
| 扩展目录 | 只读取 `extensions/` 目录下的直接 `.jar` 文件 |
| 文件名 | 禁止 `/`、`\`、`..`、`:` 和控制字符 |
| 符号链接 | 拒绝加载 |
| 重复 ID | 后加载者被拒绝 |

扩展没有签名校验，也不会自动从网络下载。SHA-256 只用于日志和 `info` 展示，不代表安全沙箱。

绝对不要：

- 从网页、聊天、命令参数或远程 API 直接下载并加载扩展 JAR
- 允许普通玩家上传扩展
- 加载来源不明的编译产物
- 把私钥、数据库密码或真实 web token 写进扩展 JAR

---

## 14. 本地安装与调试

### 14.1 安装

把构建好的 JAR 直接放到：

```text
标准版：plugins/LiteBrawl/extensions/
Custom 版：plugins/LiteBrawl-Custom/extensions/
```

然后执行：

```text
/lb extension load my-extension.jar
```

或重启服务器，让 `extensions-load-on-start` 自动加载。

### 14.2 查看状态

```text
/lb extension list
/lb extension info <id>
/lb status
```

可确认：

- 是否成功加载
- 扩展 ID、版本、文件名
- 来源 JAR
- SHA-256
- 数据目录
- 当前加载数量

### 14.3 更新扩展

推荐步骤：

```text
1. /lb extension unload <id>
2. 替换 extensions/ 下的 JAR
3. /lb extension load <新文件名.jar>
```

或者替换同名文件后：

```text
/lb extension reload <id>
```

Windows 上如果 JAR 被占用导致无法覆盖，先执行 `unload`，再替换文件并重新 `load`。

### 14.4 常见错误

| 现象 | 常见原因 | 处理 |
|---|---|---|
| `缺少 litebrawl-extension.yml` | 清单不在 JAR 根目录，或被放进了子目录 | 重新打包，确保 `jar tf` 能直接看到该文件 |
| `main 未实现...` | 入口类没有实现 `LiteBrawlExtension` | 检查类声明和包名 |
| `主类和无参构造器必须是 public` | 类或构造器为包私有 | 改成 `public` |
| `不支持的扩展 API 版本` | `api` 不是 `1` | 与当前 LiteBrawl 版本匹配 |
| `扩展 ... 已加载` | 相同 `id` 已在运行 | 先 `unload` 或修改 `id` |
| 命令注册了但输入后提示未启用 | 扩展已卸载，命令节点仍在命令树中 | 重新加载扩展；彻底移除需重启 |
| 命令被占用 | 其他插件、纸命令或其他扩展使用同名/别名 | 换命令名和别名 |
| 监听器触发两次 | 同一个监听器被注册两次，或重载前旧任务未清理 | 检查 `registerListener` 调用和 `onDisable` |
| 重载后配置没变化 | 扩展缓存了旧配置对象或未重新读取 | 重新读取文件并更新内部字段 |
| 卸载后任务仍在运行 | 周期任务没有在 `onDisable` 取消 | 保存 `BukkitTask` 并调用 `cancel()` |
| 升级后出现 `NoClassDefFoundError` | 缺少依赖，或依赖被错误设为 `provided` | 检查 POM 和 `jar tf` |
| `IncompatibleClassChangeError` | 用错误版本 Paper API 编译或污染了父类加载器 | 用 Paper 1.21.1 API 重新 clean 编译 |
| 更新后行为仍是旧代码 | 旧扩展仍在运行或有静态/线程引用 | 重启服务器验证，确保 `onDisable` 彻底清理 |

---

## 15. 标准版与 Custom 版差异

扩展代码应尽量只依赖：

```java
com.litebrawl.extension.*
com.litebrawl.api.*
org.bukkit.*
```

这样同一份扩展 JAR 可以同时运行在两个版本。

| 项目 | 标准版 | Custom 版 |
|---|---|---|
| 数据根目录 | `plugins/LiteBrawl/` | `plugins/LiteBrawl-Custom/` |
| 扩展目录 | `plugins/LiteBrawl/extensions/` | `plugins/LiteBrawl-Custom/extensions/` |
| 扩展数据目录 | `extensions/<id>/` | `extensions/<id>/` |
| 管理命令 | `/lb extension ...` | `/lbc extension ...` |
| 扩展 API | `api: 1` | `api: 1` |
| 权限节点 | `litebrawl.extension` | `litebrawl.extension` |

Custom 版的 hotfix 签名机制只作用于 `.hotfix` 热更新包，不作用于扩展 JAR。

如果扩展只通过 `ExtensionContext` 获取路径，不要硬编码 `plugins/LiteBrawl` 或 `plugins/LiteBrawl-Custom`。

---

## 16. 测试清单

发布扩展前至少完成：

1. `mvn clean package` 成功
2. `jar tf` 确认清单和入口类存在
3. 在 Paper 1.21.1 上首次加载成功
4. 执行 `/lb extension info <id>` 确认版本和 SHA-256
5. 触发每个事件，确认没有重复执行
6. 执行每个命令，测试控制台、玩家、权限和 Tab 补全
7. 修改配置并重启/重载，确认配置值保存和读取正确
8. 执行 `/lb extension unload <id>`，确认监听器立即停止工作
9. 卸载后等待超过一个周期任务间隔，确认没有后台日志或定时任务继续运行
10. 执行 `/lb extension reload <id>`，确认命令和监听器只工作一次
11. 关闭服务器，确认 `onDisable()` 没有异常

---

## 17. 参考文件

- 扩展示例：`tools/extension-example/`
- 扩展接口：`src/main/java/com/litebrawl/extension/LiteBrawlExtension.java`
- 上下文 API：`src/main/java/com/litebrawl/extension/ExtensionContext.java`
- 清单解析：`src/main/java/com/litebrawl/extension/ExtensionManifest.java`
- 加载器：`src/main/java/com/litebrawl/extension/ExtensionManager.java`
- 公开事件：`src/main/java/com/litebrawl/api/event/`
