# i18n 合并到 1.1.0 基线 · 合并报告

> 任务：把 `feat/i18n` 的多语言改造并到已发布的 1.1.0 基线上，标准仓与 Custom 仓各出一条
> 「既有 1.1.0 全部修复、又多语言」的干净分支，为下一版发布做准备。
> 本轮只做本地合并、构建与测试：**不推送、不建 tag、不建 Release、不改版本号**。

---

## 0. 结论（含下一轮衔接信息）

**合并完成，两个分支都是绿的。** 后续「恢复热更新」的任务请在这两个分支上继续。

| 用途 | 分支名 | 最终 SHA | 工作树路径 |
|---|---|---|---|
| 标准仓 | `release/1.1.0-i18n` | `f755520` | `D:\A-Code\LiteBrawl\.worktrees\i18n-merge` |
| Custom 仓 | `release/1.1.0-custom-i18n` | `c58e4aa` | `D:\A-Code\LiteBrawl\.worktrees\i18n-merge-custom` |

- 两个分支都同时含有 `release/1.1.0` 的第三轮修复与 `feat/i18n` 的全部多语言改造。
- 两个工作树 `git status` 均为空（干净）。
- 离线构建：`mvn -o -B clean test` 与 `mvn -o -B clean package` 在两个分支都通过。
  标准仓 **230 个测试全绿**，Custom 仓 **251 个测试（1 skip）**。
- 合并产物里 **没有热更新实现残留**（源码与两个 jar 逐项核对，见 §4），
  这正是下一轮恢复热更新要用的干净起点。
- 版本号保持 `1.1.0-Release` 不动，`CHANGELOG` 的 1.1.0 条目未改。

---

## 1. 合并方式与分支拓扑

**方式：cherry-pick（不是 merge）。** 优先方案，理由是历史更干净——两个分支的提交序列
与 `feat/i18n` 的 4 个提交一一对应，冲突解决记录在各自的 commit 里，不会把两条线绞在一起。

```
release/1.1.0-i18n        release/1.1.0-custom-i18n
        d23b322                    4327ccc          ← 1.1.0 已发布基线
           │                          │
   ┌───────┼───────┐          ┌───────┼───────┐
d284436  e09ddad  b531d27  f755520  b4a1644  cf4eac4  194c5a9  c58e4aa
  │         │         │        │         │         │         │
e8a0cff  8e8ebf5  bef2730  a47c123                      （与 feat/i18n 的 4 个提交一一对应）
```

- `feat/i18n`（`a47c123`）的父提交是 `15f54c1`（`feat/hardening`），**不含第三轮修复，
  也不含热更新移除提交**。所以 cherry-pick 时 i18n 侧的代码里还留着第三轮之前的旧写法，
  这正是冲突的来源。
- 两条基线与 `feat/i18n` 的共同祖先都是 `15f54c1`；`release/1.1.0` 与
  `release/1.1.0-custom` 的共同祖先是 `6f501ae`。
- 合并的净差异（相对各自 1.1.0 基线）**恰好等于 i18n 的改动面**：
  标准仓 52 个文件 `+4573 / -627`，Custom 仓 53 个文件 `+4589 / -627`
  （多出的 1 个是 §3.4 说的 `BootPlugin.java` 适配）。

### 1.1 一次返工（如实记录）

第一次在标准仓合并时，我用编辑器工具匹配冲突标记行时，**截断了行尾的一个右括号**，
导致中间提交 `e0055f8` 单独编译不过。当时的标准仓分支是 4 个提交叠好的状态，
再往里插一个修复提交会留下「某个中间提交不可编译」的脏历史。

处理方式：**把标准仓分支整个重做了一遍**——`reset --hard d23b322` 回到基线，重新
cherry-pick 4 个提交，冲突解决时把匹配范围锚定到冲突标记行的**下一行**，从根上排除
截断风险。现在 `release/1.1.0-i18n` 的 4 个提交**逐个都能编译通过**，历史是干净的。
Custom 仓从一开始就用这个做法，没有返工。

---

## 2. 冲突点逐条处理取舍

标准仓与 Custom 仓的冲突点**完全相同**（3 个文件），取舍一致。Custom 仓另有 1 处
架构适配（非冲突）。

### 2.1 `GameService.givePendingPurchases()` — R3 异步取件 vs 本地化文案

| | 1.1.0 基线（HEAD） | i18n 侧（e8a0cff） |
|---|---|---|
| 取件 | `plugin.shop().consumePending(player, pending -> {…})` 异步回调 | `List<ItemStack> pending = plugin.shop().consumePending(player)` 旧同步签名 |
| 提示 | `Msg.info(…, "<green>已发放 %count% 件商店购买的道具。</green>", "count", …)` | `Msg.info(…, plugin.messages().text(player, "game.pending-delivered", "count", …))` |

**取舍：保留第三轮的异步回调结构，只把文案换成 i18n 的语言键。**

- 保留的原因：异步取件是 R3 修复——库慢/库挂时每个进战场的玩家都不会把主线程按住最多 5 秒。
  i18n 侧那套旧同步签名来自 `15f54c1`，是**第三轮修复之前**的写法，直接采纳等于把 R3 退回去。
- 文案等价性：`zh_CN.yml` 的 `game.pending-delivered` 文案是
  `"<green>已发放 %count% 件商店购买的道具。</green>"`，与原硬编码**逐字相同**；
  `Msg.info` 走 MiniMessage 解析（`Msg.mini`），颜色标签照旧生效，**玩家看到的输出不变**。

### 2.2 `ShopService.consumePending()` — 批次号 + 后台线程 vs 旧签名

| | 1.1.0 基线（HEAD） | i18n 侧（8e8ebf5） |
|---|---|---|
| 签名 | `void consumePending(Player, Consumer<List<ItemStack>> deliver)` | `List<ItemStack> consumePending(Player)` |
| 取件 | `profile.nextDeliveryBatch()` + `PendingDelivery.takeWithBatch(profile, batch, …)` | `PendingDelivery.take(profile, …)` |
| 线程 | 整个流程在 `runTaskAsynchronously` 里，主线程只在最后把物品交到背包 | 全程主线程 |
| 重复发放防护 | 主线程交付前 `profile.isCurrentBatch(batch)` 校验，被更新批次取代就丢弃 | 无 |
| 落库失败 | 切回主线程给玩家提示 | `plugin.messages().send(player, "shop.delivery-failed")` |

**取舍：保留第三轮整套机制，只把落库失败的提示换成 i18n 的语言键；i18n 侧那套旧签名与
`return List.of()` 分支整体丢弃。**

- 保留的原因：批次号是 N13「至多一次」的判据——「至多一次」从同步落库换成了批次号，
  5 秒超时后异步写可能晚到，靠批次号保证同一批不会被发两遍。`takeWithBatch` 与
  `isCurrentBatch` 都是第三轮新增的 API，采纳 i18n 侧会直接丢掉这层防护。
- 文案等价性：`zh_CN.yml` 的 `shop.delivery-failed` 与原硬编码文案**逐字相同**。
- 附带：这段代码整体**不在最终净差异里**（见 §5.2），即第三轮的批次/异步块在合并后
  **逐字节未变**，这是「R3 没被覆盖」最硬的证据。

### 2.3 `CombatTagService.inCombat()` — CombatTagLedger vs 旧内联 Map

| | 1.1.0 基线（HEAD） | i18n 侧（bef2730） |
|---|---|---|
| 存储 | `CombatTagLedger`（纯逻辑、可单测） | `Map<UUID, Long> tags` 内联 |
| 退出 | `markQuit(uuid)` 记退出时刻，重连后 30 秒内仍算战斗中 | `tags.remove(uuid)` 直接清掉 |
| 提示 | `Msg.info(…, "<green>已脱离战斗模式。</green>")` | `plugin.messages().send(player, "combat.untagged")` |

**取舍：保留 ledger 实现，把提示换成 i18n 的语言键；i18n 侧那套内联 Map 整体丢弃。**

- 保留的原因：ledger 是 N5 的核心——「拔线就等于免费脱战」的修复。采纳 i18n 侧那套
  `tags.remove()` 就等于把 N5 退回去。
- 文案等价性：`combat.untagged` 的中文文案与原硬编码**逐字相同**。
- 附带：删掉了 `import com.litebrawl.util.Msg`（合并后已无引用）。

### 2.4 Custom 版专属适配：`LiteBrawlPlugin.pluginJar()`

这一条**不是冲突**，是 i18n 特性在 Custom 架构下的编译适配，但必须说明。

- i18n 新增 `public java.io.File pluginJar() { return getFile(); }`，
  供 `LanguageService.bundledResources()` 枚举 jar 里的 `lang/*.yml`。
- 标准版 `LiteBrawlPlugin extends JavaPlugin`，`getFile()` 是 protected，自己能调 → 没问题。
- **Custom 版 `LiteBrawlPlugin extends CoreBase`**（`CoreBase implements Plugin`，不是
  `JavaPlugin`），拿不到 `getFile()` → 编译失败 `找不到符号: 方法 getFile()`。
  `PluginMeta`（Paper 1.21.1 的 `io.papermc.paper.plugin.configuration.PluginMeta`）也没有
  `getFile()`，所以没有插件侧 API 能直接拿到 jar 路径。

**取舍：只给 boot 层加一个访问器，其余不动。**

- `BootPlugin`（Custom 版唯一真正的 `JavaPlugin`）新增
  `public File pluginJar() { return getFile(); }`；
- Custom 版 `LiteBrawlPlugin.pluginJar()` 改为 `return host().pluginJar();`。

这是**新增 API**，不改变 boot/ 对用户的既有契约；`boot/` 依旧不在可编辑载荷里
（`lbc/payload` 排除 `com/litebrawl/boot/**`），用户改 `bin/` 下的代码不受影响。
运行时编译载荷时 classpath 含 Custom jar，`BootPlugin.pluginJar()` 可正常解析。

---

## 3. 热更新残留逐项核对（结论：基线无热更新 ✓）

按任务要求的 7 个落点逐项查，**标准仓与 Custom 仓各一次**，源码与 jar 都查。

| # | 核对项 | 标准仓 | Custom 仓 |
|---|---|---|---|
| 1 | `HotfixLoader` / `HotfixModule` 两个类 | ✗ 不存在 | ✗ 不存在 |
| 2 | `hotfix/` 包目录 | ✗ 不存在 | ✗ 不存在 |
| 3 | `HotFix/` 目录 | ✗ 不存在 | ✗ 不存在 |
| 4 | `config.yml` 的 `hotfix:` 段 | ✗ 无生效段（仅注释） | ✗ 无生效段（仅注释） |
| 5 | `/lb hotfix` | ✓ 仅提示桩 | ✓ 仅提示桩 |
| 6 | `release.yml` / `build.yml` 打 `.hotfix` | ✗ 无任何 hotfix 字样 | ✗ 无任何 hotfix 字样 |
| 7 | 网页面板热更新统计块 | ✗ 无 | ✗ 无 |
| 8 | **jar 内条目** | ✗ 0 条命中 | ✗ 0 条命中 |

**具体证据：**

- **源码全量扫描**（`git grep -in "hotfix" -- src .github tools`）只命中 4 类：
  1. `LiteBrawlPlugin.warnLegacyHotFixFolder()` —— 旧 `HotFix/` 目录**只提示、不加载**：
     ```java
     private void warnLegacyHotFixFolder() {
         java.io.File legacy = new java.io.File(getDataFolder(), "HotFix");
     ```
  2. `RootCommand.java:84` `case "hotfix" -> hotfix(sender, args);` + `:886` 提示桩方法体：
     ```java
     private void hotfix(CommandSender sender, String[] args) {
         msg(sender, "<yellow>本版本不支持热更新。</yellow>"
                 + "<newline><gray>更新方式只有一种：</gray><white>停服 → 换 jar → 起服</white>"
                 + "<newline><gray>游戏内 /lb reload 只重读 config.yml / messages.yml，"
                 + "不会重新加载已加载的类。</gray>");
     }
     ```
  3. `config.yml:580-583` —— 整段是 `#` 注释（`# 本版本不支持热更新：…`），
     正则扫描 `^\s*hotfix` **0 命中**，即没有任何生效的 `hotfix:` 键。
  4. `plugin.yml:12` —— 只有一行**注释**列举管理子命令，plugin.yml 里**没有** hotfix 命令声明。
- **jar 级核对**（解包列条目）：
  - 标准版 `LiteBrawl-1.1.0-Release.jar`：`jar tf | Select-String hotfix` → **0 条**；
    `lang/` 下 `en_US.yml`、`zh_CN.yml` 都在。
  - Custom 版 `LiteBrawl-Custom-1.1.0-Release.jar`：**0 条**；
    `lang/en_US.yml`、`lang/zh_CN.yml` 都在；载荷 `lbc/payload/` 内 **0 条** hotfix。
- CHANGELOG / README / docs 里的 hotfix 字样是**历史记录与移除说明**，不是实现。

> 这一节是「1.1.0 基线无热更新」这份事实的证据，供下一轮恢复热更新时作为起点。

---

## 4. 第三轮修复逐条核对（结论：未被 i18n 覆盖 ✓）

第三轮 = `0b2d54e`（标准版 12 项）+ `4a5282a`（Custom 版 R5/R6），CHANGELOG 1.1.0 条目
共列 15 项（标准 13 + Custom 2）。

**核对方法**：不只查「代码里还有没有这个关键词」，而是查**合并相对 1.1.0 基线的净差异**
——如果第三轮修复所在的文件根本不在差异里，就等于逐字节未变；如果在差异里，就逐个 hunk 看
删掉的是不是逻辑。

### 4.1 修复所在文件的净差异

第三轮 `0b2d54e` 改过 **24 个 main 源文件**（不含测试）。合并后：

- **17 个逐字节未变**（压根不在差异列表里）——这是最强证据：
  `BoardRegistry.java`、`ClickCooldown.java`、`CombatTagLedger.java`、`Profile.java`、
  `ProfileCache.java`、`SqlStorage.java`、`AutoRespawnService.java`、
  `BattleDeathRules.java`、`BountyLedger.java`、`BountyService.java`、
  `LethalBlockService.java`、`LethalRestoreLedger.java`、`SpectateRegistry.java`、
  `EmeraldScanner.java`、`MapService.java`、`PendingDelivery.java`、`AtomicFiles.java`。
- **7 个被合并触及**（全部只改文案来源）：`BoardService`、`CombatTagService`、
  `ProfileService`、`PlayerListener`、`SpectateService`、`GameService`、`ShopService`。
- 审计批的 `WebConfigServer.java`（R1 / N10 / N14 的落点）同样**逐字节未变**。
- Custom 侧 `ServerPaths.java`、`JarIndex.java`、`BinFallback.java`、
  `WebConfigServer.java` 等 **全部逐字节未变**。

### 4.2 逐项结论

| 项 | 内容 | 合并后 | 证据 |
|---|---|---|---|
| N4 | 载入期间的改动不被库里数据覆盖（`pendingCoins`/`pendingExperience`/`pendingSettings`，hydrate 叠加） | ✅ 保留 | `Profile.java` 逐字节未变；39 处增量标记 |
| N3 | 秒退不留幽灵档案（下线后还在飞的载入不得塞回缓存） | ✅ 保留 | `ProfileService.java` 仅改错误文案（`game.data-load-failed`），载入逻辑未动 |
| N5 | 拔线不再等于脱战/洗赏金（退出保留战斗标签，赏金只清连杀） | ✅ 保留 | `CombatTagService` 保留 ledger + `markQuit`；`PlayerListener.onQuit` 的 `plugin.bounty().markQuit(...)` / `plugin.combatTag().markQuit(...)` 两行未动，只**新增**了 `plugin.languages().forget(...)` |
| R3 | 进战场不把主线程按住 5 秒（批次号 + 后台线程，主线程零等待） | ✅ 保留 | `ShopService` 的批次/异步块**不在净差异里**（逐字节未变）；`GameService` 只改了提示行 |
| R2 | 点全息榜加 1 秒冷却；保存去抖 + 原子写 + 后台写盘 | ✅ 保留 | `ClickCooldown.java`、`AtomicFiles.java`、`BoardRegistry.java` 均逐字节未变；`BoardService` 只改文案来源 |
| N7 | 榜单刷新定时器主线程抓快照；面板注册表并发安全 | ✅ 保留 | `BoardRegistry.java` 逐字节未变（并发实现 6 处标记） |
| N11 | 退出/停服清掉即死方块临时切换的游戏模式，60 秒过期 | ✅ 保留 | `LethalBlockService.java` 逐字节未变；`PlayerListener.onQuit` 的 `plugin.lethalBlocks().clearRestore(...)` 未动 |
| N12 | `MapService.all()` 返回不可变快照 | ✅ 保留 | `MapService.java` 逐字节未变 |
| N8 | `/map scan` 不跨图写坐标；扫描中拒绝 `/maps select` | ✅ 保留 | `MapService.java` 逐字节未变 |
| R4 | 观战/自动再进场要求「确实在战场上」，大厅 `/kill` 不被卷走 | ✅ 保留 | `SpectateService.java`、`AutoRespawnService.java` 逐字节未变；`SpectateService` 只改提示 |
| R1 | 网页保存把口令写成 `***`（保存前还原掩码） | ✅ 保留 | `WebConfigServer.java` 逐字节未变（26 处掩码相关标记） |
| N10 | 反代后面速连坐全服（可信反代走 XFF 最后一跳） | ✅ 保留 | `WebConfigServer.java` 逐字节未变（3 处 X-Forwarded-For） |
| N14 | 无 `Content-Length` 的请求体一律拒收 | ✅ 保留 | `WebConfigServer.java` 逐字节未变（8 处 Content-Length 相关） |
| R5 | Custom：bin 缺类不再新旧混版，整体降级 | ✅ 保留 | `BinFallback.java` 逐字节未变 |
| R6 | Custom：serverRoot 逐个校验推导 + jar 列表 mtime 缓存 | ✅ 保留 | `ServerPaths.java`、`JarIndex.java` 逐字节未变 |

**被触及的 7 个文件里，删掉的行全部是「硬编码中文文案 → 语言键」，没有一行逻辑被删。**
例如 `BoardService` 的全息榜：

```diff
-        Component result = Msg.mini(Msg.replace(plugin.settings().boardTitle(), "board", label));
+        // 全息榜是实体：固定用服务器默认语言，不按玩家切（玩家级别的语言在聊天里）
+        Component result = Msg.mini(Msg.replace(plugin.messages().server("board.holo.title"), "board", label));
```

---

## 5. 多语言功能在合并后仍成立（四项 + 键集）

| # | 要求 | 结论 | 证据 |
|---|---|---|---|
| 1 | `/lb lang` 能查看 / 切换 / 持久化 | ✅ | `RootCommand.java:107` `private void lang(CommandSender, String[])`：`/lb lang` 显示当前语言 + 服务器默认 + 用法；`/lb lang list` 列可用语言；`/lb lang <代码>` 切换。`LanguageService.set()` → `profile.setSetting(SETTING_KEY, code)` + `profile.setSetting(SETTING_MODE_KEY, MODE_MANUAL)` + `plugin.profiles().saveAsync(profile)`；数据未载入时先写 `pendingSave`，载入完成后补写（不丢这次选择） |
| 2 | 广播按每个收件人自己的语言分别发送 | ✅ | `MessageService.broadcastWith()` 先按玩家收集 `code(player)`，再 `renderPerRecipient(catalog(), langs, key, placeholders)` 逐人渲染后逐人 `Msg.send`；控制台补一条默认语言。`GameService.deathBroadcast()` 同理：Bukkit 的 `deathMessage` 只有一份 Component，做不到按人切，所以清掉原生那条、按观看者各自语言各发一条 |
| 3 | 全息榜与 NPC 名用 `config.yml` 的 `language.default` | ✅ | `config.yml` 有 `language: default: zh_CN` + `auto-detect: true`；全息榜走 `plugin.messages().server(...)`（服务器默认语言），NPC 名走 `plugin.messages().server("npc.name." + npc.type.id())`——都用 `server()` 而不是 `text(player, …)` |
| 4 | 语言文件缺失 / 键缺失 / YAML 语法坏时不抛异常，按「玩家语言 → 服务器默认 → jar 内置 zh_CN → 键名本身」回退 | ✅ | `LangCatalog.resolve(code, key)` 正是这四环：`Source.PLAYER` → `Source.DEFAULT` → `Source.BUILTIN`（jar 里的 `lang/zh_CN.yml`）→ `Source.KEY`（返回键名本身）；`LangFile` 解析失败只记成 invalid、取值返回 null，自然落到下一环，不抛给调用方 |
| 5 | `zh_CN.yml` 与 `en_US.yml` 键集完全一致 | ✅ | 构建期护栏 `LangFileCoverageTest.bothLanguageFilesDefineTheSameKeys()` + `bothLanguagesHaveTheSameNumberOfKeys()`；本次构建中通过 |

**对应的 i18n 测试类（本次新增，标准仓 52 个测试）：**

```
LangCatalogTest                 17
LangFileCoverageTest             6
LanguageChoiceStateTest          7
LanguageRoutingTest              6
LegacyMigrationTest             12
LanguagePreferencePersistenceTest 4
                                ---
                                 52
```

容错用例包括：`missingKeyFallsBackToServerDefaultThenBuiltinThenKeyName`、
`malformedFileIsInvalidButDoesNotThrow`、`brokenOverlayLayerIsSkippedButOthersStillLoad`、
`missingLanguageFileFallsBackWithoutLosingTheMessage`、
`brokenLegacyYamlIsParsedAsInvalidAndDoesNotThrow`。

---

## 6. 离线构建与测试（真实输出）

全部 `mvn -o`（离线），Maven 3.9.14 / JDK 21.0.10。

### 6.1 标准仓 `release/1.1.0-i18n`（工作树 `.worktrees/i18n-merge`）

`mvn -o -B clean test`：

```
[INFO] Tests run: 230, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
[INFO] Total time:  8.703 s
```

`mvn -o -B clean package`：

```
[INFO] Tests run: 230, Failures: 0, Errors: 0, Skipped: 0
[INFO] Building jar: D:\A-Code\LiteBrawl\.worktrees\i18n-merge\target\LiteBrawl-1.1.0-Release.jar
[INFO] BUILD SUCCESS
[INFO] Total time:  10.710 s
```

产物：`target/LiteBrawl-1.1.0-Release.jar`（18,966,973 bytes）

**230 ≥ 基线 178 ✓**（1.1.0 基线 178 个测试 / 31 个测试类 → 合并后 230，多出的 52 个是 i18n 测试）

### 6.2 Custom 仓 `release/1.1.0-custom-i18n`（工作树 `.worktrees/i18n-merge-custom`）

`mvn -o -B clean test`：

```
[WARNING] Tests run: 251, Failures: 0, Errors: 0, Skipped: 1
[INFO] BUILD SUCCESS
[INFO] Total time:  8.885 s
```

`mvn -o -B clean package -Pcustom-bin`：

```
[WARNING] Tests run: 251, Failures: 0, Errors: 0, Skipped: 1
[INFO] Building jar: D:\A-Code\LiteBrawl\.worktrees\i18n-merge-custom\target\LiteBrawl-Custom-1.1.0-Release.jar
[INFO] BUILD SUCCESS
[INFO] Total time:  11.617 s
```

产物：`target/LiteBrawl-Custom-1.1.0-Release.jar`（19,257,609 bytes）

**251 ≥ 基线 199 ✓**（同样多出 52 个 i18n 测试）

唯一的 1 个 skip 是 `com.litebrawl.boot.ServerPathsTest` —— Windows 无软链权限，
属于任务说明里允许 skip 的那一个。

---

## 7. jar 身份核对

### 7.1 标准版 `LiteBrawl-1.1.0-Release.jar`

| 项 | 结果 |
|---|---|
| `plugin.yml` `name` | `LiteBrawl` ✅ |
| `plugin.yml` `main` | `com.litebrawl.LiteBrawlPlugin` ✅ |
| `plugin.yml` `version` | `1.1.0-Release` ✅（未改版本号） |
| 命令 | `litebrawl` / `maps` / `map` / `shop` / `start` / `stats` / `leaderboard` / `sidebar` / `team` / `cosmetic` / `spawn` / `board` / `play` / `vote` / `link` ✅ |
| 语言资源 | `lang/zh_CN.yml`、`lang/en_US.yml` ✅ |
| hotfix 条目 | 0 ✅ |

### 7.2 Custom 版 `LiteBrawl-Custom-1.1.0-Release.jar`

| 项 | 结果 |
|---|---|
| `plugin.yml` `name` | `LiteBrawl-Custom` ✅ |
| `plugin.yml` `main` | `com.litebrawl.boot.BootPlugin` ✅ |
| `plugin.yml` `version` | `1.1.0-Release` ✅ |
| 命令 | `lbc` + 同样的业务命令（**不注册** `litebrawl`）✅ |
| 语言资源 | `lang/zh_CN.yml`、`lang/en_US.yml` ✅ |
| hotfix 条目 | 0 ✅ |
| 载荷 | `lbc/payload/` 共 110 条（27 目录项 + **83 个 `.java`**） |
| 载荷 vs 源码树 | 83 个 `.java` **逐字节 SHA-256 比对全部一致**；源码有而 jar 缺 = 0，jar 有而源码没有 = 0 ✅ |
| 载荷内 hotfix | 0 条 ✅ |

> 载荷数从 1.1.0-custom 基线的 105 条变成 110 条，多出的 5 个是 i18n 新增的源文件
> （`chat/ClientLocale.java`、`chat/LangCatalog.java`、`chat/LangFile.java`、
> `chat/LanguageService.java`、`chat/LegacyTextImporter.java`）。文件数 83 与源码树一致。

---

## 8. 没做的事

- **没有 push**，两个远端都没有新分支、没有新 tag、没有 Release。
  核对结果：origin 只有 `main=dff4c24` + `release/1.1.0=d23b322` + 原有 tag；
  custom 只有 `main=dff4c24` + `release/1.1.0=4327ccc` + 原有 tag。
- **没有改 `main`**（仍是 `dff4c24`），**没有动 `feat/i18n`**（仍是 `a47c123`），
  没有动 `feat/hardening` / `feat/fix3` / `feat/fix3-custom` / `fix-audit` /
  `feat/core-loop` / `custom-bin` / `release/1.1.0` / `release/1.1.0-custom`。
- **没有碰其它已有工作树**：`audit-origin-main`、`core-loop`、`custom-bin`、
  `feat-auto-20261206-af053981`、`fix3`、`fix3-custom`、`hardening`、`i18n`、
  `release-1.1.0`、`release-1.1.0-custom` 的 HEAD 全部保持原值。
- **没有改版本号**：`pom.xml` 的 `1.1.0-Release` 未动；**没有动 `CHANGELOG` 的 1.1.0 条目**
  （两仓 `pom.xml` 与 `CHANGELOG.md` 在净差异中均为 0 改动）。
- **没有改 `pom.xml` 的依赖**，没有引入任何新的第三方依赖。
- **没有做恢复热更新的任何工作**：本轮只在**基线侧**确认「1.1.0 无热更新实现残留」，
  没有新增、修改或删除任何 hotfix 相关代码/配置/命令/网页面板/workflow。
  恢复热更新（带签名 / 白名单 / 权限校验）请在 `release/1.1.0-i18n`（SHA `f755520`）
  与 `release/1.1.0-custom-i18n`（SHA `c58e4aa`）上继续，
  主要会动的文件是 `RootCommand.java`、`config.yml`、网页面板、workflow。
- **没有起真实 Paper 服务端做运行时验证**：本轮全部结论来自代码级核对 + 离线单元测试 +
  jar 解包核对。`/lb lang` 的交互、广播按人分流、全息榜/NPC 名取默认语言，
  均有对应单元测试覆盖（`LanguageChoiceStateTest`、`LanguageRoutingTest`、
  `LangCatalogTest` 等），但**没有在真实服务端点过一遍**。

---

## 9. 附：怎么复现

```powershell
# 标准仓
cd D:\A-Code\LiteBrawl\.worktrees\i18n-merge
mvn -o -B clean test
mvn -o -B clean package

# Custom 仓
cd D:\A-Code\LiteBrawl\.worktrees\i18n-merge-custom
mvn -o -B clean test
mvn -o -B clean package -Pcustom-bin

# jar 核对
jar tf target\LiteBrawl-1.1.0-Release.jar | Select-String hotfix, "^lang/"
jar tf target\LiteBrawl-Custom-1.1.0-Release.jar | Select-String hotfix, "^lang/", "^lbc/payload/"
```
