# LiteBrawl 第四轮自查（只读审计）

- 审计对象：`D:\A-Code\LiteBrawl\.worktrees\hotfix-core`，分支 `feat/hotfix-core`，HEAD `3e2b15d`
- 基线状态：审计前后 `git status --porcelain` 均为空（工作树干净，无改动、无提交、无新分支/tag）
- 离线测试：`mvn -o -B test` → `Tests run: 325, Failures: 0, Errors: 0, Skipped: 0`（BUILD SUCCESS）
- 本轮聚焦：前几轮未覆盖的面（`com.litebrawl.hotfix.*` 新代码、命令/权限面、并发、数据一致性、资源边界）
- 前几轮已修条目（N1/N2/N6/N9/N13/R1/R2/N5）在本分支历史里已包含，本文不重复列为缺陷；核对结论见 §4

---

## 1. 已确认缺陷（按严重度）

### 【高】H1 `/lb reload` 会把所有已生效热更新的配置覆盖静默抹掉，补丁仍显示"已加载"

- **位置**
  - `src/main/java/com/litebrawl/LiteBrawlPlugin.java:454-459`（`reload()` → `reloadConfig()` → `reloadRuntime()` → `refreshHotfixPolicy()`）
  - `src/main/java/com/litebrawl/LiteBrawlPlugin.java:480-488`（`applyRuntimeOverrides` 写的是 `getConfig()` 这个内存对象）
  - `src/main/java/com/litebrawl/hotfix/HotfixLoader.java:258-273`（`setPolicy`/`applyPolicy` 只重建 verifier+runner，**不会重放 rules**）
- **触发条件**：`hotfix.enabled: true` 且已 `/lb hotfix load` 一个带 `rules:` 的补丁；然后管理员执行 `/lb reload`（这是 config.yml 里写明的"改完档位执行 /lb reload 生效"的标准操作）。
- **后果**：`reloadConfig()` 把 `newConfig` 换成从磁盘重读的新对象（见下方证据），补丁写进旧对象的所有数值全部消失；而 `HotfixLoader.loaded` 里的条目、`/lb hotfix list`、`/lb hotfix info`（`rules=…`）、网页面板 `hotfixDetail` 仍然如实报告"已加载、覆盖 N 项"。也就是**界面说生效、实际已失效**。之后 `unload` 还会把加载前的旧值再写一遍，等于二次覆盖。
- **证据（bytecode，实测反编译 paper-api 1.21.1）**
  ```
  public FileConfiguration getConfig();
     0: getfield newConfig; ifnonnull 11; invokevirtual reloadConfig; // 只有 null 时才加载
    11: getfield newConfig; areturn                                     // 之后一直是同一个对象

  public void reloadConfig();
     0: loadConfiguration(configFile) -> putfield newConfig;            // 无条件换成磁盘新对象
  ```
  加上 `reload()` 就是先 `reloadConfig()`（换对象）再重建运行时，中间没有任何重放逻辑。
- **是否已实际复现**：未动态复现（需要真实 JavaPlugin 生命周期）。属**代码级已确认**：调用链只有这一条路径，没有第二处会把 rules 写回 `getConfig()`。
- **修复方向（仅建议）**：`reload()` 里在 `reloadConfig()` 之后、`refreshHotfixPolicy()` 之前，把 `HotfixLoader.loaded` 里各补丁的 `rules` 重新 `applyOverrides` 一次（顺序按加载顺序），或让 `HotfixLoader` 暴露 `reapplyAll()`。

### 【高】H2 停服时 `onDisable` 会经由 `unloadAll()` 重新启动 8 个已停止的调度器；最坏情况中断整个 `onDisable`

- **位置**
  - `src/main/java/com/litebrawl/LiteBrawlPlugin.java:440-443`（onDisable 里 `hotfixes.unloadAll()`）
  - `src/main/java/com/litebrawl/hotfix/HotfixLoader.java:541-545`（unload 里 `host.applyOverrides(entry.previous)`）
  - `src/main/java/com/litebrawl/LiteBrawlPlugin.java:480-511`（`applyOverrides` → `reloadRuntime()` → `sidebar/rotation/tab/display/boost/bottles/mobCleanup/bots.restart()` + `applyWorldRules()`）
  - `src/main/java/com/litebrawl/ui/TabService.java:45-48`、`src/main/java/com/litebrawl/scoreboard/ScoreboardService.java:89-92`（`restart() = stop(); start()`，`start()` 里 `runTaskTimer`）
- **触发条件**：停服 / 重启时存在一个带 `rules:` 的已加载补丁（`hotfix.enabled: true`）。
- **后果（两条路都不可接受）**
  1. 若服务端拒绝为"已禁用插件"注册任务（Bukkit `CraftScheduler` 的 `IllegalPluginAccessException: Plugin attempted to register task while disabled`），异常从 `unload` 冒泡——注意 `HotfixLoader.unload` 的 try 只包住 `module.disable()`（`HotfixLoader.java:533-539`），`applyOverrides` 在 try 之外——继续穿过 `unloadAll()` 到 `onDisable`，**`storage.close()`（`LiteBrawlPlugin.java:444-450`）就不会执行**，日志里出现 "Error occurred while disabling LiteBrawl"。
  2. 若不抛异常，则停服阶段白做一次 `settings.reload()` + 8 个调度器 stop/start + `applyWorldRules()`，并把已 `stop()` 的服务重新拉起来，纯属在关服路径上制造副作用。
- **是否已实际复现**：未起真服复现（本机没有 1.21.1 服务端实例）。属**代码级已确认**：`unloadAll → applyOverrides → reloadRuntime` 这条链是确定的，两种分支的后果都不依赖额外假设。
- **修复方向（仅建议）**：`onDisable` 里用一个"只还原内存配置、不重建运行时"的路径（例如 `applyOverridesOnly(map)`），或在 `unload` 中捕获运行时重建的异常。

### 【中】M1 两个补丁覆盖同一个配置键时，卸载任意一个会把另一个仍在加载的补丁的覆盖一起抹掉（**已实际复现**）

- **位置**：`src/main/java/com/litebrawl/hotfix/HotfixLoader.java:436`（`previous.putIfAbsent(path, host.config().get(path))`，每个补丁各自记一份"加载前的值"）＋ `:541-545`（unload 无条件把这份"加载前的值"写回）
- **触发条件**：补丁 A、B 都覆盖 `demo.number`（实际配置里的任何键都可以），先加载 A 再加载 B，然后 `/lb hotfix unload A`。
- **后果**：B 的覆盖被 A 的"加载前值"覆盖掉；B 仍在 `loadedIds` 里、`detail(B).rules` 仍显示 `demo.number=300`，但内存里已经是原始值 100。等于"卸载一个补丁随机打掉另一个补丁"，且状态与内存不一致。
- **复现输出**（在临时目录用 `HotfixLoader.Host` 假宿主 + permissive 档跑真实加载器，非 mock 逻辑）
  ```
  == 1) 先加载 a（demo.number -> 200）
    [log]  热更新已应用: patch-a（覆盖 1 项配置）
    apply(a) = null · demo.number = 200
  == 2) 再加载 b（demo.number -> 300）
    [log]  热更新已应用: patch-b（覆盖 1 项配置）
    apply(b) = null · demo.number = 300
  == 3) 卸载 a（b 仍在加载中）
    [log]  已还原 1 项被热更新改动过的配置
    unload(a) = null · demo.number = 100
  == 4) 加载器此刻的状态
    loadedIds = [patch-b]
    b 仍记录为已加载 = true · b 的 rules = {demo.number=300}
    但内存里的真实值 = 100
  ```
- **修复方向（仅建议）**：`previous` 按"键 → 覆盖栈"记录，unload 时只回退到"当前栈顶（若被其它补丁压着就回退到那个补丁的值）"，或干脆禁止两个补丁覆盖同一键。

### 【中】M2 模块 `enable()` 抛异常时只回滚配置、关 ClassLoader，**不回滚模块已经做出的副作用**（半个补丁生效）

- **位置**：`src/main/java/com/litebrawl/hotfix/HotfixLoader.java:482-492`（`module.enable()` 失败 → `rollbackConfig` + `closeLoader`，**没有调用 `module.disable()`**）；同类路径 `:500-524`（`loaded.put` 之后若 `auto-disable-after` 或日志抛异常，catch 里同样只回滚配置 + `closeLoader`，不 disable）
- **触发条件**：补丁模块在 `enable()` 里先注册监听器 / 起定时任务 / 改游戏状态，再抛异常（很常见的"初始化到一半失败"）。
- **后果**：插件报告"模块初始化失败，已回滚配置"，但模块已注册的监听器、已排的任务仍在跑，且它们引用的类来自一个已被 `close()` 的 `URLClassLoader`。`/lb hotfix list` 里看不到这个补丁，服主无从察觉，也无法用 `/lb hotfix unload` 清掉它。
- **是否已实际复现**：未复现（需要一个会抛异常的模块包）。属**代码级已确认**：失败路径上确实没有 `disable()` 调用，与 `HotfixModule.disable()` 的语义（`HotfixModule.java:25-27`"卸载时调用"）矛盾。
- **修复方向（仅建议）**：失败路径上也调用一次 `module.disable()`（包在 try/catch 里，避免二次异常掩盖原始错误），再关 loader。

### 【中】M3 补丁包的体积/class 上限用的是**压缩包里声明的尺寸**，可被伪造；permissive 档没有摘要兜底

- **位置**：`src/main/java/com/litebrawl/hotfix/HotfixLoader.java:822-830`（`entry.getSize()` 累加总量、`info.classBytes += size`）、`:833-844`（用这些声明值判上限）、`:922-948`（`extractClasses` 直接 `Files.copy`，没有任何实际字节计数）
- **对照**：`src/main/java/com/litebrawl/hotfix/HotfixDigest.java:40-47` 的注释明确写了"这是真实解压后的字节数，不是压缩包目录里写的那个数——后者可以伪造"，但**加载器自己的上限恰恰用的是后者**。
- **触发条件**：balanced/strict 档要靠 `HotfixDigest` 的真实读取上限（单条目 32MB / 总量 64MB）兜住，所以风险有限；**permissive 档 `requireSignature()==false`，`verifier.verify()` 直接 return，摘要根本不计算**，此时 `inspectPackage` 的声明尺寸就是唯一的闸门。
- **后果**：permissive 档下一个把 central directory 里 `size` 写成小值、实际解压很大的包，可以绕过 `max-class-bytes` / `max-patch-bytes`，往 `HotFix/.cache/<id>/` 写任意大小的文件（磁盘写满 / 时间占用）。
- **是否已实际复现**：未构造恶意 zip 实测。属**代码级已确认**（上限读的是 `getSize()`，解压路径没有计数）。
- **修复方向（仅建议）**：`extractClasses` 里累计实际写入字节数并在超过 `maxClassBytes` 时中止；`inspectPackage` 对 `getSize()<0` 与"实际读取量"做二次核对。

### 【低】L1 `/lb bot spawn <数量>` 数量完全不受限（配置文件里的同名项是 0..32）

- **位置**：`src/main/java/com/litebrawl/command/RootCommand.java:1462-1472`（`Integer.parseInt` 后原样传给 `spawnBots`）；`src/main/java/com/litebrawl/bot/BotService.java:126-155`（只挡 `amount <= 0`，正数循环生成）；对照 `src/main/java/com/litebrawl/Settings.java:535`（配置读入时 `Math.max(0, Math.min(32, …))`）
- **触发条件**：管理员误输入 `/lb bot spawn 50000`。
- **后果**：主线程一次性生成数万个实体（每个都 `randomSpawn()` + `spawnOne`），服会卡死数十秒到数分钟；`/lb bot clear` 之前这些假人一直存在。配置项有钳位、命令没有，属于同类输入两套规则。
- **是否已实际复现**：未实测（不敢在真服上跑）。属**代码级已确认**。

### 【低】L2 `/lb boost start|schedule add` 的倍率可以是负数或 NaN，静默反转/清零奖励

- **位置**：`src/main/java/com/litebrawl/command/RootCommand.java:1205`、`:1276`（`Double.parseDouble`，无校验）；`src/main/java/com/litebrawl/boost/BoostService.java:216-225`（只校验 `seconds <= 0`）；`:197`（`Math.round(amount * boost.multiplier)`）
- **触发条件**：`/lb boost start coins 600 -3` 或 `/lb boost start coins 600 NaN`。
- **后果**：倍率为负时被击杀的奖励变成负值（击杀反而扣币/扣经验）；`NaN` 经 `Math.round` 变成 0，所有击杀奖励静默归零。命令不报错、`/lb boost info` 照常显示 `x-3.0` / `xNaN`。
- **是否已实际复现**：未实测（`Math.round(Double.NaN)==0L`、`Math.round(-3*x)` 为负是 JDK 确定行为）。属**代码级已确认**。

### 【低】L3 定时加成 id 用 `schedules.size()+1` 生成，删一个再加会撞号

- **位置**：`src/main/java/com/litebrawl/boost/BoostService.java:273`（`"s" + (schedules.size() + 1)`）；`:417-437`（按 id 作为 YAML 键落盘）、`:391-413`（按 id 读回）
- **触发条件**：添加 s1、s2 → 删 s1（size 变 1）→ 再添加 → 新 id 又是 `s2`。
- **后果**：内存里两条 `s2`；`removeSchedule("s2")` 用 `removeIf` 会一次删掉两条；落盘时两个 `schedules.s2.*` 互相覆盖，重启后静默少一条（YAML 重复键折叠）。
- **是否已实际复现**：未实测。属**代码级已确认**。

### 【低】L4 网页面板把补丁 id 直接塞进 innerHTML，缺 HTML 转义

- **位置**：`src/main/resources/web/index.html:969`、`:971`（`${s.hotfixes}`、`${h.id}` 进模板字符串后写入 innerHTML）；数据源 `src/main/java/com/litebrawl/web/WebConfigServer.java:245-260`（只做 JSON 转义 `q()`，不做 HTML 转义）
- **触发条件**：补丁 manifest 的 `id:`（或文件名派生的 id）里含 HTML/JS；管理员打开面板概览页。
- **后果**：面板内 stored XSS（可读取同源页面里的 token、代管理员发保存请求）。攻击者需先能放一个补丁包进 `HotFix/` 目录，所以是"已取得文件写权限后的二次放大"，定低。
- **是否已实际复现**：未实测。属**代码级已确认**（该行确实无转义，同轮的其它字段已有 `escapeHtml` 处理，这里漏了）。

### 【低】L5 `/lb` 的 Tab 补全不看权限

- **位置**：`src/main/java/com/litebrawl/command/RootCommand.java:1530-1536`（`args.length == 1` 时无条件返回 `reload/coins/exp/help`）
- **触发条件**：任意无 `litebrawl.admin` 的玩家输入 `/lb ` + Tab。
- **后果**：只泄露子命令名（不含数据）；`maps`/`map`/`leaderboard` 因为命令级 `permission` 由服务端过滤，不受影响。属一致性问题而非安全事件，定低。
- **是否已实际复现**：未实测（`litebrawl` 在 plugin.yml 里没有 permission，因此不会被服务端过滤，这点已由 `plugin.yml:14-17` 确认）。

### 【低】L6 MySQL 模式下"完整备份"静默不含数据库，提示语也不说明

- **位置**：`src/main/java/com/litebrawl/backup/BackupService.java:28-30`（javadoc："MySQL 模式不导出数据库…会在结果里说明"）；`:103-105`（`appendDatabase` 只对 SQLite 生效，失败即 `dbIncluded=false`）；`:113-115`（结果文案只有"（N 个配置文件）"）
- **触发条件**：`storage.type: mysql` 的服执行 `/lb backup now`。
- **后果**：管理员看到"已备份到 backups/xxx.zip（6 个配置文件…）"，容易以为玩家数据也备了；实际只有 yml。文案里没有"数据库未包含"的任何提示，与 javadoc 的承诺不一致。
- **是否已实际复现**：未实测。属**代码级已确认**（`appendDatabase` 走 `storage.backupTo()`，SQLite 专用实现，MySQL 分支不存在）。

---

## 2. 未获证据的推测风险（无复现，仅代码线索）

| # | 位置 | 怀疑点 | 为什么只算推测 |
|---|---|---|---|
| P1 | `HotfixLoader.java:495-497` + `HotfixActionRunner.java:327-339` | 动作里的 `delay:` 会 `runTaskLater`；若此刻插件正在禁用，`IllegalPluginAccessException` 被 `apply()` 的外层 catch 接住 → 补丁进 catch 分支（回滚配置、不移除模块副作用，同 M2），但提示"应用热更新失败" | 需要"禁用瞬间正在 load 补丁"这种极窄窗口，没有复现手段 |
| P2 | `HotfixLoader.java:388-497`（`apply` 全程在主线程） | `/lb hotfix load` 在主线程做 zip 解析 + SHA-256（最大 16MB）+ 解压 class，机械盘上可能造成数百毫秒卡顿 | 没有实测耗时；包体积上限已存在，影响面有限 |
| P3 | `RootCommand.java:596-599`、`:1449-1453` | 异步块尾部 `runTask` 若在插件禁用后执行会抛 `IllegalPluginAccessException`，在异步线程留下异常栈 | 只在关服竞态下出现，日志噪音级 |
| P4 | `SqlStorage`（单连接 + `synchronized`） | 一次慢查询（榜单/轮换）会串住所有保存线程；多服共库时争用更明显 | 没有压测数据，且设计注释已声明"并发极低"是前提 |

---

## 3. 核对过、**未发现缺陷**的面（避免下轮重复劳动）

- **i18n 回退链**（`LangCatalog.java:163-221`）：玩家语言 → 默认语言 → 内置 zh_CN → 键名，四级都不会抛异常、不会返回空白；缺键确实落到键名。`LangFile.raw` 对类型错乱返回 null（`:113-126`）。
- **监听器注册**：只在 `LiteBrawlPlugin.java:552-572` 注册一次，`reloadRuntime()` 不碰 `registerEvents`，不存在重复注册泄漏。
- **扫描半径**：`RootCommand.java:445-450` 传给扫描器的是原始 `radius`，但 `EmeraldScanner.java:76-78` 用同一公式再钳一次 `[16,1024]`，提示语与实际扫描一致（不是缺陷，只是重复计算）。
- **待发放防重**：`ShopService.java:203-252` 批次号 + 先落库后发放 + `isCurrentBatch` 丢弃旧批次 + 落库失败放回队列，路径完整。
- **签名工具一致性**：`HotfixSigner` 与插件共用 `HotfixDigest`（`:17`、`:124`），重签名时 `readEntries` 会跳过旧的 `hotfix.sig`（`:229-231`），不会产生重名条目；指纹算法两边同为"公钥末 32 字节 SHA-256 前 8 字节"（`HotfixVerifier.java:175-191` / `HotfixSigner.java:327-346`）。
- **热更新路径防护**：`resolveInFolder`（`:1093-1132`）拒分隔符/`..`/盘符/符号链接/非直属文件；`extractClasses` 走 `resolveSafe`；`inspectPackage` 拒绝对路径与 `..` 段；`.cache` 目录名经 `sanitize`（空 id → `unnamed`，不会清空整个 `.cache`）。
- **签名档位**：balanced/strict 无公钥 → `HotfixVerifier.java:94-97` 直接拒绝（不是"有公钥才验"的 fail-open）；`stripClickEvents`（`HotfixActionRunner.java:409-422`）递归清理 click 事件，`delay` 内层动作二次过白名单（`:327-338`）确实存在。
- **观战与再进场互斥**：`GameService.java:47`、`:101` 在进场/回大厅时都先 `spectate().exitState(...)` 并把 `SPECTATOR` 改回 `SURVIVAL`，观战入口 `SpectateService.offer` 对"大厅死亡/已开自动重生"直接拒绝。
- **多杀窗口**：`MultiKillWindow` 只按 `UUID` 记一条，死亡/退出 `clear`，不会无界增长（`KillstreakService.java:56-70`）。
- **`/lbc`**：`plugin.yml` 里没有这条命令（只有 `litebrawl` 及其别名 `lb`、`lbrawl`），所以"`/lbc` 各子命令权限"这一项无对象可查。

---

## 4. 前几轮已知条目的现状（按要求不重复计缺陷）

| 条目 | 本分支现状 | 依据 |
|---|---|---|
| N1 读库失败覆盖存档 | 已修 | `SqlStorage.java:394-400` 未 hydrated 拒绝保存；`:341-349` 失败返回 `FindResult.failed` |
| N2 待发放上限 / 列迁移 | 已修 | `Profile.MAX_PENDING_ITEMS` + `ShopService.java:389-394` 预检 |
| N6 先落库后发放 | 已修 | `ShopService.java:212-251` |
| N9 同源校验 | 已修 | `WebConfigServer` 的 `guard(exchange)` 路径 |
| N13 5 秒超时后异步写晚到 | 按设计保留 | 批次号丢弃旧批次，不重复发放 |
| R1 网页保存把 token/密码写成 `***` | **已修**（本分支已含） | `WebConfigServer.java:506-551` `prepareSaveBody`/`restoreMaskedSecrets`，`:776-778`、`:932-933` 两处保存路径都调用 |
| R2 点全息榜即主线程写盘查库 | 已修 | `BoardService.java:160`、`:324` 异步写；`RootCommand.java:596` 榜单异步查 |
| N5 掉线即脱战即洗赏金 | 已修 | `PlayerListener` 的 `markQuit` 路径 |

---

## 5. 约束遵守声明

- 未修改任何源码：两个工作树（`hotfix-core` 与主目录）的 `git status` 均无新增/修改的已跟踪文件
- 未提交、未 push、未建分支或 tag、未切换任何工作树的分支
- 临时验证程序 `LayerRepro.java` 及其编译产物只存在于系统临时目录（`%TEMP%\lb-audit-repro`），已在使用后删除
- 本轮在 `hotfix-core` 上执行过 `mvn -o -B test`（325 通过），未执行 `clean`/`package`，未污染工作树
