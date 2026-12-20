# LiteBrawl 代码审计报告

| 项目 | 内容 |
|---|---|
| 仓库 | `https://github.com/DengzaDev/LiteBrawl` |
| 审计分支 | `main`（远程默认分支） |
| 审计提交 | `dff4c24ecc042b5e47cb729376bff0d8b812160b`（2026-12-06 17:10 +0800，提交信息「移除误提交的审查用 worktree，并加入忽略规则」） |
| 技术栈 | Java 21、Paper 1.21.1 API、Maven 3.9、maven-shade 打包（内嵌 sqlite-jdbc 3.46.1.3、mysql-connector-j 9.1.0） |
| 规模 | 54 个主源码文件（约 12 000 行）、5 个测试类共 27 个 JUnit 5 用例 |
| 审计方式 | 只读。在独立工作树 `.worktrees/audit-origin-main`（detached HEAD = `dff4c24`）上审计，未修改仓库内任何产品源码、`pom.xml` 或配置文件 |
| 报告生成时间 | 2026-12-06 |

> **版本说明（重要）**：审计开始时 `origin/main` 是 `dcff0eb`（1.0.4 发布）。审计期间远程前进了两个提交：`1f1e166`「修复审计问题：网页鉴权 fail-open、CSRF、绑定码暴力破解、热更新路径穿越、token 泄露、请求体超时、赏金刷币」和 `dff4c24`「移除误提交的审查用 worktree」。本报告的全部结论、行号、代码片段均基于 **`dff4c24`**。
> 上一轮已经修掉的项（网页鉴权 fail-open、管理 token 明文进日志、`/api/config` 明文回显数据库密码、`/play` 无白名单、绑定码 6 位可枚举、热更新 `../` 路径穿越、赏金 A/B 互刷）**不再列为问题**，只在附录中作为「已修复」记录，避免重复报告。

---

## 1. 结论摘要

**整体判断：代码健康状况良好，架构比一般 Bukkit 插件扎实。**

分层清晰（command / service / data / listener 各司其职），`Profile` 用不可变快照 + revision 号解决异步保存的撕裂与脏标记误清，热更新有事务回滚，解压有 ZIP Slip 防护，网页接口有请求体限额、Host 校验与定长 token 比较，`SqlStorage` 用列白名单避免了 SQL 注入。注释解释了「为什么这么改」，看得出是踩过坑之后的代码。

**当前没有「未授权即可远程执行代码」的漏洞**，最危险的网页后台 fail-open 已在 `1f1e166` 修掉。剩下的问题集中在三类：**玩家资产不落盘**、**主线程 JDBC**、**对全世界生效的副作用**。

### 最需要立刻修的三条

1. **已付费内容只存在内存里**：商店待发放物品（`ShopService.pending`）和箭袋扩容（`QuiverService.bonus`）都不落盘，硬币却已经扣掉并持久化。服务器一重启，玩家花钱买的东西直接消失；箭袋扩容在每次死亡时也会被清空且不退钱。
   → `ShopService.java:45,274` / `QuiverService.java:28,59` / `GameService.java:192`

2. **主线程做 JDBC 查询**：`ProfileService.get()` 缓存未命中时直接在主线程读库（玩家进服后 5 tick 就会触发）；全息排行榜每 30 秒在主线程查 4 次库；网页面板所有读库都通过 `callSync` 丢到主线程。而 `SqlStorage` 是**单连接 + 全方法 synchronized**，主线程这次查询会把后台自动存档线程一起堵住。数据库稍慢就是进服卡顿、TPS 掉。
   → `ProfileService.java:29-59` / `BoardService.java:291` / `WebConfigServer.java:946-950`

3. **世界级副作用作用于所有世界**：`applyWorldRules()` 对 `getWorlds()` 里每个世界改 `doDaylightCycle`/`doWeatherCycle`；`ProtectionListener` 取消所有世界的着火、点燃、生物生成；`MobCleanupService` 每 10 秒遍历**所有世界**删除非玩家生物。装在一台还有生存世界的服务器上，会冻结别人的时间天气、删掉玩家养的动物和村民。
   → `LiteBrawlPlugin.java:422-429` / `ProtectionListener.java:64-96` / `MobCleanupService.java:60-71`

---

## 2. 漏洞清单

### V1【中】热更新是「无签名的代码加载 + 任意控制台命令」通道

**文件:行号**
- `hotfix/HotfixLoader.java:106-125`（`autoLoad`，启动时自动加载目录下所有 `*.hotfix`）
- `hotfix/HotfixLoader.java:182-196`（把 zip 里的 `.class` 解压后 `URLClassLoader` 加载并实例化）
- `hotfix/HotfixLoader.java:609-610`（`console:` 动作）
- `hotfix/HotfixLoader.java:674-682`（`cmd-as:` 动作）
- `resources/config.yml:522-523`（`hotfix.auto-load: true`，默认开启）

**问题代码**
```java
// HotfixLoader.java:609-610
if (trimmed.startsWith("console:")) {
    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), trimmed.substring("console:".length()).trim());
```
```java
// HotfixLoader.java:190-195
Class<?> raw = Class.forName(moduleName, false, loader);
if (!HotfixModule.class.isAssignableFrom(raw)) { ... }
module = (HotfixModule) raw.getDeclaredConstructor().newInstance();
```

**可触发方式**
任何能往 `plugins/LiteBrawl/HotFix/` 写入一个 `.hotfix`（zip）文件的人：其他插件的任意文件写入漏洞、SFTP/FTP 弱口令、面板/备份恢复、甚至是误放的第三方整合包。文件里写 `actions: ["console:op 攻击者"]` 或塞一个实现 `HotfixModule` 的 `.class` 即可。不需要游戏内权限，重启后 `autoLoad` 自动执行。

**影响**
以服务器进程权限执行任意 Java 代码 / 任意控制台命令，等于整服接管（可 op、可读 `config.yml` 里的 MySQL 口令、可写任意文件）。这是本项目**权限最高的一条链**，只是入口在文件系统而不是网络。

**修复建议**
1. 默认关闭自动加载：`hotfix.auto-load: false`，并把「加载热更新」明确标注为「等同于给服务器装插件，只加载你信任的文件」（写进 README）；
2. 增加可选签名：`hotfix.yml` 加 `signature:`，用 `config.yml` 里的公钥验签（Ed25519），验签失败直接拒绝；
3. 收敛动作面：`console:` 只允许白名单命令（如 `say`、`broadcast`、`time set`），或干脆删除 `console:`/`cmd-as:` 两种动作——需要执行命令的场景应写成正式插件功能；
4. `autoLoad` 只加载插件数据目录内的文件（当前 `resolveInFolder` 已做到），并对文件 owner/权限做校验（POSIX 下要求非 group/other 可写）。

---

### V2【中】`hostAllowed` 让「bind 0.0.0.0 远程访问」必然 403（安全控制误伤，会诱导管理员降级防护）

**文件:行号**
- `web/WebConfigServer.java:989-1002`（`hostAllowed`）
- `web/WebConfigServer.java:1005-1015`（`guard`，所有 `/api/*` 的第一道门）
- `resources/config.yml:580-581`（文档写法：「要外网访问改成 0.0.0.0」）

**问题代码**
```java
// WebConfigServer.java:1000-1001
return h.equals("localhost") || h.equals("127.0.0.1") || h.equals("::1")
        || h.equals("0.0.0.0") || h.equals(plugin.settings().webBind().toLowerCase(Locale.ROOT));
```

**可触发方式**
管理员按 `config.yml:580` 的说明把 `web.bind` 改成 `0.0.0.0`，然后在别的机器用 `http://<服务器IP>:8787/?token=...` 打开面板。浏览器发出的 `Host` 是 `<服务器IP>:8787`，去掉端口后是 `<服务器IP>`，既不等于 `0.0.0.0` 也不等于 bind 原值（`0.0.0.0`）→ 每个请求都是 `403 Host 不受信任`。

**影响**
文档承诺的远程管理方式**完全不可用**。管理员的实际应对通常是「把 `hostAllowed` 注掉 / 改回 127.0.0.1 之后用 SSH 隧道」——前者等于把刚刚加上的 DNS rebinding 防护删掉，回到 `1f1e166` 之前的风险状态。

**修复建议**
按「绑定的网卡」而不是「字面字符串」判断。允许：本机回环 + bind 所在的地址集合 + 显式配置的主机名：
```java
// config.yml 增加 web.allowed-hosts: []（默认空 = 仅本机）
private boolean hostAllowed(HttpExchange exchange) {
    String host = exchange.getRequestHeaders().getFirst("Host");
    if (host == null || host.isBlank()) return false;
    String h = stripPort(host.toLowerCase(Locale.ROOT));
    if (h.equals("localhost") || h.equals("127.0.0.1") || h.equals("::1")) return true;
    for (String allowed : plugin.settings().webAllowedHosts()) {
        if (h.equals(allowed.toLowerCase(Locale.ROOT))) return true;
    }
    // bind 0.0.0.0 时，允许本机所有网卡地址（用 NetworkInterface 枚举），而不是只认字面量
    return plugin.settings().webBind().equals("0.0.0.0") && isLocalAddress(h);
}
```
并在 `config.yml` 注释里写清：远程访问必须把实际访问用的域名/IP 填进 `web.allowed-hosts`。

---

### V3【低】`/api/set` 与 `/api/save` 没有接入 `requirePost`，CSRF 防护不一致

**文件:行号**
- `web/WebConfigServer.java:347-354`（`handleSet` 只检查了 method）
- `web/WebConfigServer.java:500-510`（`handleSave` 同样只检查 method）
- 对照 `web/WebConfigServer.java:1023-1045`（`requirePost`，含 `Sec-Fetch-Site` / `Origin` 校验）

**问题代码**
```java
// WebConfigServer.java:347-354
private void handleSet(HttpExchange exchange) throws IOException {
    if (!guard(exchange)) {
        return;
    }
    if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
        send(exchange, 405, "text/plain; charset=utf-8", "只接受 POST");
        return;
    }
```
```java
// WebConfigServer.java:1028-1032（requirePost 里已有的跨站判断，handleSet 没走到）
String site = exchange.getRequestHeaders().getFirst("Sec-Fetch-Site");
if (site != null && !site.equalsIgnoreCase("same-origin")
        && !site.equalsIgnoreCase("none") && !site.equalsIgnoreCase("direct")) {
    send(exchange, 403, "text/plain; charset=utf-8", "拒绝跨站请求");
```

**可触发方式**
`requirePost` 已经实现了跨站判断，但 `handleSet`/`handleSave` 走的是自己的 method 检查。当前之所以不可利用，是因为这两个接口还需要 `token`（`guard` 里的 `authorized`），跨站表单拿不到 token。

**影响**
防护只靠 token 一层。一旦出现任一种 token 泄露路径（例如面板 URL 带 `?token=` 被当作 Referer 外发、管理员把带 token 的链接发给别人、日志/截图），跨站表单就能在管理员浏览器里直接改写 `config.yml`。这是「纵深防御缺失」而不是已可利用漏洞，故定为低。

**修复建议**
两个 handler 都改为：
```java
if (!guard(exchange)) return;
if (!requirePost(exchange)) return;   // 替换掉原来的 method 判断
```
并把 `requirePost` 里的 `Origin` 判断改为「缺 Origin 且 `Sec-Fetch-Site` 也缺失时拒绝」（当前两者都可为空则放行）。

---

### V4【低】`readBody` 把「1 秒没新数据」当成 EOF，可能把截断的 YAML 写进磁盘

**文件:行号**
- `web/WebConfigServer.java:300-328`（`readBody`）
- `web/WebConfigServer.java:331-344`（`readWithWait`）
- 使用点：`web/WebConfigServer.java:355`（`/api/set`）、`500+`（`/api/save`）、`659`（`/api/file` 写文件）

**问题代码**
```java
// WebConfigServer.java:314
read = in.available() > 0 ? in.read(buffer) : readWithWait(in, buffer);
```
```java
// WebConfigServer.java:331-344
private static int readWithWait(InputStream in, byte[] buffer) throws IOException {
    for (int i = 0; i < 20; i++) {
        try { Thread.sleep(50L); } catch (InterruptedException ex) { ... return -1; }
        if (in.available() > 0) { return in.read(buffer); }
    }
    return -1;   // 1 秒内没有新字节 → 当成流结束
}
```

**可触发方式**
请求体在网络中途停顿超过 1 秒（跨地域远程管理、丢包重传、分片上传）。`readWithWait` 返回 `-1`，`readBody` 认为正文读完并返回已收到的部分。对 `/api/save` 与 `/api/file?name=config.yml`，这段**截断后的 YAML** 仍然能通过 `YamlConfiguration.loadFromString`（YAML 前 N 行通常是合法的），随后被 `Files.writeString` 整份覆盖原文件。

**影响**
配置文件被静默截断，重启后丢失后半段配置（地图、商店、外观全部回落到默认值）。而且错误提示是「请求体过大（上限 1 MB）」，会把排障方向带偏。

**修复建议**
不要用 `available()` 判断流结束——它只是「当前可读字节数」，不是 EOF 信号。改回阻塞读 + 守护线程超时，或用 `Content-Length` 精确读满：
```java
private String readBody(HttpExchange exchange) throws IOException {
    long declared = exchange.getRequestHeaders().getFirst("Content-Length") == null
            ? -1 : Long.parseLong(exchange.getRequestHeaders().getFirst("Content-Length"));
    ...
    while (total < declared || declared < 0) {
        int read = in.read(buffer);          // 阻塞读，交给下面的软超时兜底
        if (read == -1) break;
        ...
    }
    if (declared >= 0 && total != declared) return null;   // 长度不符 → 拒绝，绝不半份落盘
}
```
若要防慢速攻击，应在线程池上设 `setKeepAlive`/连接超时，而不是在应用层 sleep 轮询。

---

### V5【低】敏感值掩码的还原逻辑按「裸键名」匹配，可能串值或吃掉注释

**文件:行号**
- `web/WebConfigServer.java:413-439`（`maskSecrets`）
- `web/WebConfigServer.java:444-490`（`restoreMaskedSecrets`）
- `web/WebConfigServer.java:489-497`（`handleConfig` GET）、`691`（`handleFile` GET）

**问题代码**
```java
// WebConfigServer.java:432-434（mask 时整行重写，行内注释被丢弃）
String indent = line.substring(0, line.length() - line.stripLeading().length());
out.append(indent).append(key).append(": ").append(SECRET_MASK);
```
```java
// WebConfigServer.java:462-465（还原时以「键名」为 key，不含层级路径）
if (isSecretKey(key)) {
    real.put(key, line.substring(colon + 1).trim());
}
```

**可触发方式**
1. 在网页编辑器里保存一次 `config.yml`：`maskSecrets` 把 `  token: ""    # 首次启动自动生成...` 这一行整体改写成 `  token: ***`，注释丢失；`restoreMaskedSecrets` 只还原值，不回填注释 → 注释永久消失。
2. 将来若出现两个同名敏感键（例如多数据源各有一个 `password`），`real` 以裸键名为 key，后出现的覆盖前一个，保存时会把 A 段的密码写到 B 段。

**影响**
注释丢失属于可维护性损失（`config.yml` 的价值很大一部分在中文注释上）；同名键串值是潜在的数据损坏，但当前配置里只有一处 `password`/`token`，暂不可触发。

**修复建议**
按 YAML 路径（含缩进/父级 key）而不是裸键名匹配，并保留行内注释：
```java
// 用整行前缀(缩进+key)作为匹配键，还原时把注释一起带回来
private static String maskSecrets(String yaml) {
    // 用 org.yaml.snakeyaml 解析后只替换目标节点，再 dump（会丢注释）
    // 或者：正则只替换 "key: <value>" 里的 value，保留后面的 "# ..."
}
```
最低成本改法：`restoreMaskedSecrets` 以 `(缩进宽度 + key)` 作为 key，`maskSecrets` 用正则保留 `#` 之后的内容。

---

### V6【低】网页线程池不随 `stop()` 关闭；token 为空时每个请求都打 warning

**文件:行号**
- `web/WebConfigServer.java:88-92`（`Executors.newFixedThreadPool(4, ...)`）
- `web/WebConfigServer.java:140-143`（`stop()` 只停 `HttpServer`）
- `web/WebConfigServer.java:956-963`（`authorized` 里 token 为空时 `getLogger().warning(...)`）

**问题代码**
```java
// WebConfigServer.java:140-143
public void stop() {        if (server != null) {
        server.stop(0);
        server = null;
    }
}
```
```java
// WebConfigServer.java:960-963
if (token == null || token.isBlank()) {
    plugin.getLogger().warning("web.token 为空，网页管理接口全部拒绝；" ...
    return false;
}
```

**可触发方式 / 影响**
- 线程池 4 个 daemon 线程在 `stop()` 后仍然存活；目前 `stop()` 只在 `onDisable` 调一次，影响很小，但 `start()/stop()` 若将来被 reload 调用就会累积。
- token 为空时（例如管理员清空了 `web.token`），任何人只要持续请求 `/api/*` 就能无限刷服务端日志，写满磁盘。当前 fail-closed 是对的，只是日志写得太勤。

**修复建议**
`stop()` 里保存 executor 引用并 `shutdownNow()`；warning 改为「每个 token 状态只打一次」（用 `AtomicBoolean` 或记录上次告警时间，例如 1 分钟一次）。

---

## 3. 缺陷清单

### D1【高】已付费内容只存在内存：商店待发放物品与箭袋扩容重启即丢

**文件:行号**
- `shop/ShopService.java:45`（`pending`）
- `shop/ShopService.java:274`（购买后入队）
- `shop/ShopService.java:182-185`（只在进战场时消费）
- `game/QuiverService.java:28`（`bonus`）
- `game/QuiverService.java:59-67`（`upgrade` 只改内存）
- `game/QuiverService.java:40-47`（`stop()` 里 `bonus.clear()`，`start()` 不加载任何东西）
- `game/GameService.java:192`（死亡时 `resetBonus`）

**问题代码**
```java
// ShopService.java:44-45
/** 已买但还没发放的物品（进战场时统一给） */
private final Map<UUID, List<ItemStack>> pending = new HashMap<>();
```
```java
// ShopService.java:242（硬币已经扣掉并持久化）
profile.takeCoins(item.price());
plugin.profiles().saveAsync(profile);
```

**可触发方式**
任何玩家在商店买普通道具或箭袋扩容（`/shop`，大厅可用）。

**影响**
- 服务器重启/崩溃：`pending` 清空，玩家付过钱的道具永远发不出来；`QuiverService.bonus` 归零，扩容消失。硬币扣款已经落库，等于净损失。
- 死亡：`GameService.java:192` 调 `resetBonus` 清空扩容，玩家重新买 → 反复付费（注释说「用掉一次死亡就清空」，但没有任何提示和退款，玩家会当成 bug）。

**修复建议**
把两类状态纳入 `Profile` 持久化：
1. `Profile` 增加 `quiver-bonus` 与 `pending-items`（`pending` 可用紧凑字符串序列化，例如 `MATERIAL:amount;...`，存进已有的 `settings` 列或新增列）；
2. `QuiverService.maxFor/upgrade/resetBonus` 改为读写 Profile，`ShopService.pending` 改为读写 Profile；
3. 如果坚持「死亡清空扩容」，至少在死亡消息里明确告知，并把未消费的 `pending` 在玩家下线时折回硬币。

---

### D2【高】主线程执行 JDBC；单连接 + synchronized 会与后台存档互相堵

**文件:行号**
- `data/ProfileService.java:29-37`（`get` 缓存未命中 → `load`）与 `43-59`（`load` 里 `storage().find`）
- `listener/PlayerListener.java:28-40`（进服 5 tick 后调 `sidebar().update`）
- `scoreboard/ScoreboardService.java:238`（`render` 里 `profiles().get(player)`，默认每 1 秒一次）
- `board/BoardService.java:289-292`（全息榜 `buildText` 在主线程查库，默认每 30 秒一次 × 4 块榜）
- `board/BoardPanelGui.java:100`（`/board` 打开面板时查库）
- `web/WebConfigServer.java:946-950`（`callSync` 把网页读库丢回主线程）
- `data/SqlStorage.java:31`（单连接）、`277/306/344/388/416`（每个方法 `synchronized`）

**问题代码**
```java
// ProfileService.java:29-37
public Profile get(Player player) {
    Profile profile = cache.get(player.getUniqueId());
    if (profile == null) {
        profile = load(player.getUniqueId(), player.getName());   // → SqlStorage.find()，同步 JDBC
    } else {
        profile.setName(player.getName());
    }
    return profile;
}
```
```java
// SqlStorage.java:277
@Override
public synchronized Optional<Profile> find(UUID uuid) {
```

**可触发方式**
1. 玩家进服：`loadAsync` 是异步的，但 5 tick 后 `sidebar().update(player)` 会在缓存尚未写入时走 `get()` → 主线程 JDBC；
2. 常驻：`BoardService` 的定时任务每 `boards.update-seconds`（默认 30）在主线程查 4 次库；
3. 玩家打开 `/board` 面板、管理员打开网页 `/api/state`、`/api/db/top`、`/api/me`。

**影响**
`SqlStorage` 全类共用一条连接且方法都 `synchronized`，所以主线程这次查询会和 `ProfileService.startAutoSave` 的异步存档**争同一把锁**：主线程等 IO，后台存档也在等主线程释放监视器。数据库在远端 MySQL 或磁盘繁忙时，直接表现为进服卡顿、面板打开延迟、TPS 抖动；`callSync` 还有 5 秒超时，超时后网页返回「超时」但操作可能已经执行。

**修复建议**
1. 主线程禁止 IO：`ProfileService.get()` 只读缓存，未命中时返回占位对象并触发异步加载（或干脆在 `PlayerJoinEvent` 同步加载一次，之后全部命中）；
2. 榜单类查询改为「定时异步刷新 + 内存快照」，`buildText` 只读快照；
3. 网页 handler 不要用 `callSync` 包 JDBC：把数据查询放在 HTTP 线程（`SqlStorage` 已 synchronized，本身线程安全），只有确实需要 Bukkit 对象的才切主线程；
4. 中期把单连接换成 `HikariCP` 或至少两条连接（读/写分离），并把 `synchronized` 收敛到写路径。

---

### D3【中】插件副作用作用于「所有世界」，非专用服会破坏其它玩法

**文件:行号**
- `LiteBrawlPlugin.java:422-429`（`applyWorldRules` 遍历 `getServer().getWorlds()`）
- `listener/ProtectionListener.java:63-96`（`BlockBurnEvent`/`BlockIgniteEvent`/`EntitySpawnEvent` 全局取消，不做世界判断）
- `game/MobCleanupService.java:60-71`（`sweepAll` 遍历所有世界删生物）、`73-82`、`84-95`（区块加载时也删）
- `ProxyService`/`LobbyService` 之外，README 没有提示「必须单独开一个服」

**问题代码**
```java
// LiteBrawlPlugin.java:425-428
for (org.bukkit.World world : getServer().getWorlds()) {
    world.setGameRule(org.bukkit.GameRule.DO_DAYLIGHT_CYCLE, dayNight);
    world.setGameRule(org.bukkit.GameRule.DO_WEATHER_CYCLE, weather);
}
```
```java
// MobCleanupService.java:65-70
for (World world : Bukkit.getWorlds()) {
    removed += sweep(world);
}
```
```java
// ProtectionListener.java:64-66
@EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
public void onBurn(BlockBurnEvent event) {
    event.setCancelled(true);
}
```

**可触发方式**
把 LiteBrawl 装在一台同时跑生存/创造世界的服务器上（很常见的运维方式），或同一个服里还有别的玩法插件。

**影响**
- 所有世界时间与天气被冻结（默认 `false`），生存世界的昼夜循环停止；
- 所有世界禁止着火、禁止点燃、禁止除玩家/盔甲架外的生物生成；
- 每 10 秒删除**所有世界**的非玩家 `LivingEntity`——玩家的宠物、村民、动物、其它插件刷的 Boss 都会被静默清掉。

**修复建议**
引入「作用世界」概念，只对 LiteBrawl 注册过的世界生效：
```java
private boolean isArenaWorld(World world) {
    return plugin.maps().all().stream().anyMatch(m -> world.getName().equals(m.worldName()));
}
// applyWorldRules / onBurn / onIgnite / onSpawn / MobCleanupService.sweep 里先判 isArenaWorld
```
并在 `README.md` 顶部加一行强制提示：「本插件会接管它注册的地图世界；请勿与生存服共用同一位面」。

---

### D4【中】队伍邀请按「队伍名」而不是队伍对象解析，可能加入错误的队伍

**文件:行号**
- `team/TeamService.java:87-95`（`Invite` 只有 `teamName` + `expiresAt`）
- `team/TeamService.java:167-168`（入队时只存 `team.name`）
- `team/TeamService.java:191`（`accept` 用 `findByName` 反查）
- `team/TeamService.java:517-525`（`findByName` 遍历当前所有队伍）
- `team/TeamService.java:140`（队伍名 = 队长玩家名）

**问题代码**
```java
// TeamService.java:167-168
invites.put(target.getUniqueId(), new Invite(team.name,
        System.currentTimeMillis() + plugin.settings().teamInviteSeconds() * 1000L));
```
```java
// TeamService.java:191
Team team = findByName(invite.teamName);
```

**可触发方式**
1. 队长 A 邀请 B；
2. 邀请有效期内（默认 60 秒）A 解散队伍或退出，之后又有一个同名玩家/同名队伍出现（队长重连、改名、同名账号）；
3. B 点「接受」→ `findByName` 解析到**另一支队伍**。

**影响**
被邀请者加入的并非邀请他的那支队伍，队伍免伤关系错乱；在 8 人上限的队伍里表现为「接受后突然进了陌生人的队」。

**修复建议**
`Invite` 记录邀请者 UUID 与队伍唯一标识，`accept` 时校验三件事都成立：
```java
private static final class Invite {
    private final UUID leader;      // 新增
    private final String teamName;
    private final long expiresAt;
}
...
Team team = findByName(invite.teamName);
if (team == null || !team.leader().equals(invite.leader)) {
    invites.remove(player.getUniqueId());
    return "该邀请已失效";
}
```

---

### D5【中】新建 NPC 的 id 用 `size()+1`，删除一个后重建会覆盖已有 NPC

**文件:行号**
- `npc/NpcService.java:159-167`

**问题代码**
```java
// NpcService.java:160-163
String id = type.id() + "_" + (npcs.size() + 1);
String skin = creator == null ? "" : creator.getName();
Npc npc = new Npc(id, type, location.clone(), skin, type.label());
npcs.put(id, npc);
```

**可触发方式**
`/lb npc set shop` 两次得到 `shop_1`、`shop_2` → `/lb npc remove` 删掉一个（`size()` 变 1）→ 再 `/lb npc set shop` 生成的 id 又是 `shop_2` → `npcs.put` 覆盖原 `shop_2` 的坐标，`save()` 把 `npcs.yml` 也覆盖，`spawn()` 时旧实体被 `despawn("shop_2")` 清掉。

**影响**
管理员操作序列下已有 NPC 静默消失/位移，存档里丢一条记录；地图上会看到 NPC「自己跑掉了」。

**修复建议**
用单调计数器 + 存在性检查：
```java
private int npcSeq;   // 从 0 开始，或加载时扫描现有 id 取最大后缀
String id;
do { id = type.id() + "_" + (++npcSeq); } while (npcs.containsKey(id));
```

---

### D6【中】玩家退出时不清理按玩家维度保存的状态（含离线仍计票）

**文件:行号**
- `listener/PlayerListener.java:42-49`（`onQuit` 只清了 game/team/sidebar/profile）
- `combat/AntiFarmService.java:20`（`history`）、`75-81`（`clear`/`clearAll`，全项目无调用点）
- `game/BountyService.java:20-21`（`streaks`/`bounties`）、`78-81`（`reset`，全项目无调用点）
- `combat/CombatTagService.java:20`（`tags`）、`69-75`（`clear` 只在 `clearAll` 以外无调用）
- `vote/VoteService.java:23`（`votes`）、`30-37`（投票）、`49-51`（`tally` 统计所有票）
- `team/TeamService.java:51`（`invites`，过期的只在被接受时才删）

**问题代码**
```java
// VoteService.java:35
votes.put(player.getUniqueId(), map.id());
// VoteService.java:49-51（统计时不区分是否在线）
for (String id : votes.values()) {
    counts.merge(id, 1, Integer::sum);
}
```
```java
// AntiFarmService.java:20
private final Map<UUID, Map<UUID, long[]>> history = new HashMap<>();
```

**可触发方式**
玩家 `/vote <地图>` 后立刻下线；或长期运营中大量玩家进出（每个击杀者/被击杀者组合留一条记录）。

**影响**
1. 离线玩家的票仍然计入轮换结果，直到下一次 `rotate()` 才 `reset()`；
2. `antiFarm` 的二级 Map 与 `bounty` 的连杀记录对退出玩家永久保留（`prune` 只清理「当前击杀者自己」那张表），长期运行内存单调增长；
3. 过期邀请对象堆积（每次邀请一条，没人接受就不删）。

**修复建议**
在 `PlayerListener.onQuit` 补齐：
```java
plugin.antiFarm().clear(player.getUniqueId());
plugin.bounty().reset(player.getUniqueId());
plugin.combatTag().clear(player.getUniqueId());
plugin.votes().remove(player.getUniqueId());   // 新增方法
```
并给 `TeamService.invites` 加一个每分钟清理过期项的任务（或在 `invite/accept` 时顺带 `invites.entrySet().removeIf(e -> e.getValue().expiresAt < now)`）。

---

### D7【中】商店扣款忽略 `takeCoins` 返回值，余额检查与扣款不是原子操作

**文件:行号**
- `shop/ShopService.java:233`（预检）
- `shop/ShopService.java:242`（扣款，返回值被丢弃）

**问题代码**
```java
// ShopService.java:233-243
if (profile.getCoins() < item.price()) {
    ...
    return false;
}

profile.takeCoins(item.price());
plugin.profiles().saveAsync(profile);
```

**可触发方式**
`Profile.takeCoins` 在余额不足时返回 `false` 且**不扣钱**，但这里没有检查返回值 → 只要进入这一行就一定继续走发放分支（`unlockAndEquip` / `quivers().upgrade()` / 进 `pending`）。同时 `getCoins()` 与 `takeCoins()` 是两次独立的加锁调用，中间存在窗口。

**影响**
**待确认（并发路径）**：我逐一核对了所有会修改硬币的入口（`RootCommand` 经济子命令、`GameService` 击杀/助杀/赏金、`BotService`、网页面板不提供加币），它们全部在主线程执行，因此**当前没有找到能让余额在两次调用之间下降的可达路径**，现在还不能用它免费买东西。但这条已经是一枚「哑弹」：任何把经济操作挪到异步线程的改动，或多插件同时改同一玩家档案的场景，都会立刻变成免费购买。

**修复建议**
无论是否并发，都应让扣款结果决定后续，并删掉预检：
```java
if (!profile.takeCoins(item.price())) {
    Msg.info(player, plugin.settings().prefix(), "<red>硬币不足</red>");
    return false;
}
plugin.profiles().saveAsync(profile);
```
若要做到严格原子，把「检查+扣款+发放」放进 `Profile` 的一个 `synchronized` 方法（`tryPurchase(price, Runnable grant)`）。

---

### D8【中】`ProfileService.unload` 先移出缓存再异步保存，与快速重连存在竞态

**文件:行号**
- `data/ProfileService.java:82-85`（`unload`）
- `data/ProfileService.java:43-59`（`load`，从库里读旧值）
- 调用点：`listener/PlayerListener.java:48`

**问题代码**
```java
// ProfileService.java:82-85
public void unload(Player player) {
    Profile profile = cache.remove(player.getUniqueId());
    saveAsync(profile);
}
```

**可触发方式**
玩家退出 → 缓存条目被移除、异步保存排队 → 在该保存落库之前重新进服 → `load()` 从数据库读到**旧值**并 `putIfAbsent` 建了一个新 Profile → 之后旧对象的那次异步保存把新值写回库，或新对象的后续保存覆盖掉退出前尚未落库的收益。

**影响**
玩家重连后看到「刚赚的硬币/经验回退」。**待确认**：窗口极小（异步任务下一 tick 才执行，需要在退出后 1 tick 内完成重连），我没有构造出稳定复现的时序，因此不作为已证实缺陷。

**修复建议**
`Profile` 已经有 `revision`，可直接做乐观并发：
1. `unload` 不清缓存，改为「异步保存成功后再按 revision 移除」；
2. 或让 `SqlStorage.save` 带上版本条件：`UPDATE ... SET ... WHERE uuid=? AND revision < ?`（SQLite 用 `WHERE` 子句模拟 CAS），旧快照写不进去。

---

### D9【低】没有击杀者时赏金被静默吞掉

**文件:行号**
- `game/GameService.java:193`（无条件 `claim`）
- `game/GameService.java:226-233`（只在 `killer != null && killer.isOnline()` 分支里发放）

**问题代码**
```java
// GameService.java:193
long stolenBounty = plugin.bounty().claim(victim);
```
```java
// GameService.java:226-233
if (stolenBounty > 0L) {
    long paidBounty = Math.round(plugin.boost().applyCoins(killer, stolenBounty) * farmFactor);
    killerProfile.addCoins(paidBounty);
```

**可触发方式**
被赏金玩家掉岩浆/摔死/被假人打死（`getKiller()` 为 `null` 或不是在线玩家）。

**影响**
`claim` 已经把赏金与连杀清零，但没有任何人领取，赏金直接蒸发；玩家会觉得「我的悬赏莫名其妙没了」。

**修复建议**
```java
if (killer == null || !killer.isOnline()) {
    plugin.bounty().restore(victim, stolenBounty);   // 新增：无击杀者则退回
}
```
或把 `claim` 挪进 `killer != null` 分支，无击杀者时只清连杀、保留赏金。

---

### D10【低】`/lb reload` 与网页写文件的重载语义不一致

**文件:行号**
- `LiteBrawlPlugin.java:386-401`（`reloadRuntime`：没有 `maps.load()`，`boards.reload()` 不重启定时器，`rotation.restart()` 会把倒计时重置）
- `board/BoardService.java:149-161`（`reload` 不 cancel/重建 `task`）
- `web/WebConfigServer.java:666-680`（网页保存 `maps.yml` 时会额外调 `plugin.maps().load()`）

**问题代码**
```java
// LiteBrawlPlugin.java:386-401
public void reloadRuntime() {
    settings.reload();
    messages.load();
    cosmetics.load();
    shop.load();
    boards.reload();
    sidebar.restart();
    rotation.restart();   // 每次 reload 都把轮换倒计时重置成完整周期
    ...
}
```
```java
// BoardService.java:149-153（没有动 task）
public void reload() {
    removeAllEntities();
    load();
    refreshAll();
}
```

**可触发方式**
1. 直接改 `maps.yml` 后执行 `/lb reload` → 不生效（需要重启）；但通过网页面板保存 `maps.yml` → 生效。同一个文件两条路径行为不同；
2. 改 `boards.update-seconds` 后 `/lb reload` → 不生效（定时器还是旧周期）；
3. 任何一次 `/lb reload`（以及网页保存任意配置触发的 `reload`）都会把地图轮换倒计时重置为满值，玩家看到「刚提示 30 秒轮换，结果重置了」。

**影响**
配置生效时机不可预期，排障时容易误判；轮换节奏被打断。

**修复建议**
- `reloadRuntime()` 里补 `maps.load()`（`MapService.load` 自带 activeId 兜底）；
- `BoardService.reload()` 里先 `if (task != null) task.cancel()` 再按新的 `boardUpdateSeconds` 重建；
- `rotation.restart()` 保留剩余时间：`restart()` 里若 `remainingSeconds > 0` 则沿用，只有配置里的 `rotation.seconds` 变了才重置。

---

### D11【低】商店 `byKey` 用小写键，但物品 PDC 里存的是原始大小写

**文件:行号**
- `shop/ShopService.java:113-114`（`byKey.put(key.toLowerCase(...))`）
- `shop/ShopService.java:160`（PDC 写入 `item.key()` 原值）
- `shop/ShopService.java:192-202`（读取时再 `toLowerCase` 查表）

**问题代码**
```java
// ShopService.java:113-114
byKey.put(key.toLowerCase(Locale.ROOT), item);
bySlot.put(slot, item);
```
```java
// ShopService.java:200-201
String key = meta.getPersistentDataContainer().get(priceKey, PersistentDataType.STRING);
return key == null ? null : byKey.get(key.toLowerCase(Locale.ROOT));
```

**可触发方式**
config 里出现仅大小写不同的两个 key（YAML 键区分大小写，例如 `Apple` 与 `apple`，放在不同 slot）。`bySlot` 会保留两个槽位并都渲染出来，但 `byKey` 只剩后写入的那一个。

**影响**
GUI 上两个槽位，点击任意一个都解析到**同一件商品**，玩家以为买的是 B，实际扣的是 A 的价、给的是 A 的货。

**修复建议**
`load()` 里对 `byKey` 做重复检测并告警跳过（与 `bySlot` 同款处理），并把 PDC 里也统一存小写 key。

---

### D12【低】对外暴露内部可变集合

**文件:行号**
- `team/TeamService.java:78-80`（`Team.members()` 直接返回 `LinkedHashSet`）
- `boost/BoostService.java:249-251`（`schedules()` 返回内部 `List`）
- `map/MapService.java:135-137`（`byIdView()` 返回内部 `Map`）
- `data/Profile.java:193-195`（`isDirty` 非同步读 `volatile`，可接受；但 `getName` 之外还有同类不一致）

**问题代码**
```java
// TeamService.java:78-80
public Set<UUID> members() {
    return members;
}
```

**可触发方式 / 影响**
当前所有调用方（`broadcastTeam`、`infoItem`、`/lb boost schedule list`、命令补全）都只读，且都在主线程，所以暂时不会真的抛 `ConcurrentModificationException`。但这是典型的「可变状态外泄」：任何新增的异步遍历或外部增删都会踩坑。

**修复建议**
`return Collections.unmodifiableSet(members);`、`return List.copyOf(schedules);`、`return Collections.unmodifiableMap(maps);`

---

### D13【低】`Cosmetic.price()` 是死配置，改它没有任何效果

**文件:行号**
- `cosmetic/Cosmetic.java:45-47`（只有定义）
- `shop/ShopService.java:105`（真实售价来自 `shop.items.<key>.price`）
- `resources/config.yml:230` 与 `config.yml:532`（两处都写了 `price`）

**问题代码**
```java
// Cosmetic.java:45-47
public long price() {
    return price;
}
```
全项目搜索 `Cosmetic.price()` 无任何调用点。

**可触发方式 / 影响**
管理员按 `cosmetics.items.*.price` 调价 → 商店价格不变，只有 `shop.items.*.price` 生效。属于配置陷阱，会反复被问到。

**修复建议**
二选一：删掉 `cosmetics.items.*.price` 并在注释里写明「售价以 `shop.items` 为准」；或让 `ShopService.load()` 对 `special: cosmetic` 的商品改用 `cosmetic.price()`，并删除 `shop.items` 里的重复价格。

---

### D14【低】即死方块判定把创造模式永久切成生存，且不恢复

**文件:行号**
- `game/LethalBlockService.java:95-108`

**问题代码**
```java
// LethalBlockService.java:103-107
if (player.getGameMode() == GameMode.CREATIVE) {
    player.setGameMode(GameMode.SURVIVAL);
}
player.damage(1.0E9D);
```

**可触发方式**
管理员（创造模式）踩到竹马赛克/站在其上被轮询命中。

**影响**
被强制切换为生存模式且不会恢复；如果管理员正在用创造模式做地图，会突然掉落、掉血、甚至被别的机制杀死，排查时容易误判为「插件把我踢出创造」。

**修复建议**
记录原游戏模式并在死亡/重生后恢复：
```java
GameMode original = player.getGameMode();
if (original == GameMode.CREATIVE) player.setGameMode(GameMode.SURVIVAL);
player.damage(1.0E9D);
Bukkit.getScheduler().runTaskLater(plugin, () -> {
    if (player.isOnline() && !player.isDead() && player.getGameMode() == GameMode.SURVIVAL) {
        player.setGameMode(original);
    }
}, 2L);
```
或者干脆跳过创造模式玩家（`litebrawl.bypass.lethal` 已有权限位，创造模式玩家通常也有）。

---

### D15【低】队伍邀请表不清理过期项

**文件:行号**
- `team/TeamService.java:51`（`invites`）
- `team/TeamService.java:187-190`（只在被接受时才 `remove`）

**问题代码**
```java
// TeamService.java:51
private final Map<UUID, Invite> invites = new LinkedHashMap<>();
```

**可触发方式 / 影响**
队长反复邀请不同玩家、被邀请者从不点接受 → 每条邀请永久留在 Map 里。长期运营会缓慢增长（每条几十字节，影响有限，但与 D6 同源）。

**修复建议**
在 `invite()` 与 `accept()` 里顺带 `invites.entrySet().removeIf(e -> e.getValue().expiresAt < now)`，或用每 30 秒一次的定时任务清理。

---

## 4. 工程质量观察

1. **超大类**：`RootCommand.java` 1168 行（16 个子命令 + tab 补全全在一个类）、`Settings.java` 1130 行（配置读取 + 400 行 getter）、`WebConfigServer.java` 1050 行（HTTP handler + 掩码 + 限速 + 鉴权）。三者都在「加一个功能就变大」的轨道上，建议按子命令/handler 拆分。
2. **测试覆盖偏窄但方向正确**：27 个用例集中在 `Period`、`Profile` 序列化/并发、`Msg` 占位符、热更新路径过滤——都是纯逻辑。**没有任何 Bukkit 交互测试**（无 MockBukkit），所以像 D1（不落盘）、D2（主线程 IO）、D3（全局副作用）这类最严重的问题无法被现有测试发现。
3. **构建工具链**：`pom.xml` 里只有 compiler / surefire / shade，没有 checkstyle、spotbugs、pmd、spotless。按要求**没有新增依赖**；如果需要静态检查，建议后续单独加一个 profile 而不是塞进主构建。
4. **死代码**：`MapService.resetScanner()`（266-272，无调用点，导致扫描卡住时无法人工复位）、`ShopService.pendingCount()`（187-190）、`WebConfigServer.hint()`（1120-1122）、`ProxyService.servers()`（38-40，白名单修复时直接读了 `settings().proxyServers()`，这个方法仍无人调用）。
5. **吞异常基本合理**：`SqlStorage` 补列的 `catch (SQLException ignored)`、`HotfixLoader` 关 ClassLoader 的 `catch (IOException ignored)` 都属于「失败也无可作为」的场景，且大多带了注释说明，不算坏味道。
6. **注释质量高**：大量注释写的是「为什么」而不是「是什么」（例如 `Profile` 的 revision、`ChatListener` 的占位标记、`repairColumnShift` 的列错位还原），这对后续维护价值很高，建议保持。
7. **配置与代码的双向漂移**：`cosmetics.items.*.price`（D13）、`proxy.servers` 曾经无人使用（已修）、`boards.update-seconds` 改后不生效（D10）——建议给每个配置项在 `config.yml` 注释里标明「是否热重载生效」。

---

## 5. 附录

### 5.1 审计对象

- 仓库：`DengzaDev/LiteBrawl`
- 分支：`main`
- **commit：`dff4c24ecc042b5e47cb729376bff0d8b812160b`**
- 审计前的提交历史（近 3 条）：
  - `dff4c24` 移除误提交的审查用 worktree，并加入忽略规则
  - `1f1e166` 修复审计问题：网页鉴权 fail-open、CSRF、绑定码暴力破解、热更新路径穿越、token 泄露、请求体超时、赏金刷币
  - `dcff0eb` 发布 1.0.4：头顶称号、切图传送、建造模式、昼夜天气、战斗限制与安全加固
- 审计工作树：`d:\a-code\litebrawl\.worktrees\audit-origin-main`（detached HEAD，只读；已加入 `.gitignore`）
- 主工作区 `d:\a-code\litebrawl`：**未修改任何文件**

### 5.2 覆盖范围

**完整通读（逐行）**
- `command/RootCommand`、`web/WebConfigServer`、`hotfix/HotfixLoader`、`LiteBrawlPlugin`、`Settings`
- `data/Profile`、`data/ProfileService`、`data/SqlStorage`、`data/Storage`
- `game/GameService`、`game/KitService`、`game/QuiverService`、`game/BountyService`、`game/ProtectionService`、`game/BuildModeService`、`game/LobbyService`、`game/LethalBlockService`、`game/MobCleanupService`、`game/ArrowService`
- `combat/CombatService`、`combat/CombatTagService`、`combat/AntiFarmService`
- `listener/PlayerListener`、`listener/CombatListener`、`listener/ProtectionListener`、`listener/ChatListener`、`listener/ShopListener`
- `team/TeamService`、`vote/VoteService`、`map/MapService`、`map/RotationService`、`map/EmeraldScanner`、`shop/ShopService`、`shop/ShopItem`、`boost/BoostService`、`npc/NpcService`（创建/删除/持久化）、`board/BoardService`（生命周期/查询）、`board/BoardPanelGui`、`settings/PersonalGui`、`settings/PlayerSettingsService`、`cosmetic/CosmeticService`（查询/购买/装备）、`proxy/ProxyService`、`backup/BackupService`、`chat/MessageService`、`ui/TabService`、`rules/BottleService`、`util/Msg`、`scoreboard/ScoreboardService`（渲染路径）、`display/DisplayService`（渲染路径）、`bot/BotService`（生成/自动补员路径）
- `resources/plugin.yml`、`resources/config.yml`（全部 601 行）、`resources/web/index.html`（脚本部分）
- 所有测试类：`PeriodTest`、`ProfileConcurrencyTest`、`ProfileSerializationTest`、`HotfixPathTest`、`MsgReplaceTest`

**只做了定向核查（未逐行通读）**
- `bot/BotService` 的 AI/寻路细节（1-120 行已读，其余只核查了 `entities()`、`refreshVisibility`、死循环风险）
- `display/DisplayService` 的队伍渲染细节（已读 `refresh`、`displayName`、`prefix`、`suffix` 路径）
- `settings/SettingsGui`、`cosmetic/CosmeticGui`：只核查了点击事件是否 `setCancelled` 与物品来源判定（结论：都做了 `Holder` 判定 + `setCancelled`，无刷物品路径）
- `util/Heads`、`cosmetic/Cosmetic`、`cosmetic/CosmeticType`、`data/Period`：只做了符号/调用点核对

**未覆盖及原因**
- 真实服务端联调：环境内没有 Paper 1.21.1 运行时，未做进服/战斗/重载的端到端验证；所有结论均来自静态阅读。
- MySQL 后端：只审了 SQL 与连接构造，未连真实 MySQL 验证方言差异（`ON DUPLICATE KEY`、`VALUES()` 在 8.0.20+ 已废弃但可用）。
- 并发压力：没有 JMH/压力测试，D8 的时序窗口未能量化。

### 5.3 跑过的工具与真实输出

**`mvn -B test`（在 `dff4c24` 上执行）**
```
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0 -- in com.litebrawl.data.PeriodTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0 -- in com.litebrawl.data.ProfileConcurrencyTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0 -- in com.litebrawl.data.ProfileSerializationTest
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0 -- in com.litebrawl.hotfix.HotfixPathTest
[INFO] Tests run: 7, Failures: 0, Errors: 0, Skipped: 0 -- in com.litebrawl.util.MsgReplaceTest
[INFO] Tests run: 27, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

**静态检查工具**：`pom.xml` 未配置 checkstyle / spotbugs / pmd / spotless，按要求未新增依赖，因此没有可运行的现成静态检查。替代手段为人工通读 + 危险模式检索，检索项包括：
`hasPermission|setOp|isOp`、`runTaskAsynchronously|new Thread|ExecutorService`、`PlayerMoveEvent|setVelocity|isFlying`、`innerHTML|eval(|document.write`、`TODO|FIXME|HACK`、`.servers()|pendingCount()|resetScanner()|hint(`。

**JDK 源码核对**：为确认 `HttpServer.setExecutor(null)` 的串行语义，读了本机 JDK 21 的 `sun/net/httpserver/ServerImpl.java`，`DefaultExecutor.execute` 直接 `task.run()`（即在调度线程上串行执行）。该问题已由 `1f1e166` 改为固定线程池修复。

### 5.4 已修复项（`1f1e166`，不再列为问题）

| 项 | 修复方式 | 位置 |
|---|---|---|
| 网页鉴权 fail-open（token 为空放行） | 改为 `return false`，并加定长比较 | `WebConfigServer.java:956-980` |
| 管理 token 明文进启动日志 | 日志改打 `baseUrl()`，token 只在自动开浏览器时用 | `LiteBrawlPlugin.java:231-235` |
| `/api/config`、`/api/file` 明文回显数据库密码/token | 新增 `maskSecrets` / `restoreMaskedSecrets` | `WebConfigServer.java:413-490` |
| 跨站请求可切图/停加成 | 新增 `requirePost`（`Sec-Fetch-Site` + `Origin`） | `WebConfigServer.java:1023-1045` |
| 绑定码 6 位可枚举 | 改 `SecureRandom` + 每 IP 5 分钟 10 次 + 冲突重试 | `WebConfigServer.java:741-795` |
| 玩家令牌走 query 泄露 | 只认 `X-Player-Token` 请求头 | `WebConfigServer.java:797-802` |
| 热更新 `../` 路径穿越 | `resolveInFolder` 拒绝分隔符/`..`/盘符，`sanitize` 去掉 `.` | `HotfixLoader.java:750-800`、`833-846` |
| `/play` 任意服务器名 | 强制 `proxy.servers` 白名单 + 名字白名单正则 | `ProxyService.java:54-85` |
| 赏金 A/B 互刷 | 赏金与助杀都乘 `farmFactor`，重复击杀不涨连杀 | `GameService.java:226-280` |
| 金币加法溢出归零 | 新增 `safeAdd` 饱和到 `Long.MAX_VALUE` | `Profile.java:120-160` |
| 慢速连接占满后台 | `setExecutor(newFixedThreadPool(4))` + 请求体时限 | `WebConfigServer.java:88-92`、`300-344` |
