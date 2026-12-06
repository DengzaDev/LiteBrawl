# LiteBrawl 缺陷修复报告

| 项目 | 内容 |
|---|---|
| 输入 | `AUDIT-REPORT.md`（审计基线 `dff4c24`）+ `docs/feature-research.md` + 用户本轮新报的两个地图问题 |
| 工作树 | `D:\A-Code\LiteBrawl\.worktrees\feat-auto-20261206-af053981`（未 commit / push / merge） |
| 构建 | `mvn -DskipTests package` → BUILD SUCCESS，产物 `target/LiteBrawl-1.0.4-Release.jar`（18.0 MB） |
| 测试 | `mvn test` → **Tests run: 55, Failures: 0, Errors: 0, Skipped: 0** |
| 报告生成时间 | 2026-12-06 |

---

## 1. 结论

**19 条审计项（V2–V6 + D1–D14）全部修复，2 条新报地图问题全部修复；Maven 构建通过、55 个单测全绿。**

- V1（热更新无签名加载 + `console:` 命令通道）按任务要求**不在本轮范围**，`hotfix/` 目录零改动。
- 有 4 条按核实结论调整了判断，不是"照单硬改"：
  - **D7** 审计自己标了「待确认」：我逐一核对了所有改硬币的入口，确实**全部在主线程**，当前不可利用。仍然修了——把「预检 + 扣款」改成「由 `takeCoins` 返回值决定」，是 3 行改动、零行为风险，同时把哑弹拆掉。
  - **D8** 审计标「待确认」，核实结论是**顺序确实反了**（先移缓存再异步保存，重连必读旧值），不是"窗口太小所以不算"，已改为「保存成功后再移缓存」。
  - **D12** 审计把 `Profile.isDirty` 也算进来：核实后 `dirty` 是 `volatile`，读到旧值最多让一次存档多看/少看一个玩家，**无需修复**；只修了真正外泄的三个可变集合。
  - **D13** 是纯配置陷阱，代码本身没 bug：删掉模板里 8 处死配置，并对已有服务器上残留的 `cosmetics.items.*.price` 加一条启动告警，指明真实售价位置。
- 死亡清空箭袋扩容这条（D1 附带问题）选择**改为不清空**：退款需要知道当初付了多少（价格来自 `shop.items`，可能被改过），实现退款要额外存价格，改动面大且容易和促销/调价打架；扩容本身有 `kit.max-arrow-bonus` 封顶，"永久滚雪球"不成立。改法就是删掉死亡时的 `resetBonus` 调用。
- 唯一没有做的是审计建议里"中期把单连接换成 HikariCP / 读写分离"（D2 的第 4 点建议），那属于架构升级，超出"修好这一条"的范围，见第 5 节。

---

## 2. 分组处理表

### A 组：用户最痛的三条

| 编号 | 标题 | 处理结果 | 涉及文件:行号 | 改法 |
|---|---|---|---|---|
| D1a | 商店待发放物品只存内存，重启即丢 | 已修复 | `ShopService.java:193,222,232,364`、`Profile.java:410-450`、`SqlStorage.java:33` | `pending` 内存 Map 删除，改为 `Profile.pendingItems`（编码串 `key\|MATERIAL\|amount\|effect\|duration\|amplifier`，一列存储）；`consumePending` 从 Profile 取走并立即落库；进战场由 `GameService.givePendingPurchases` 发放 |
| D1b | 箭袋扩容只存内存，重启归零 | 已修复 | `QuiverService.java:50,59,77`、`Profile.java:455-466` | `bonus` Map 删除，读写 `Profile.quiverBonus`（`quiver_bonus INT` 列）；购买走 `setQuiverBonus + saveAsync` |
| D1c | 死亡清空扩容且不退款 | 已修复（改为不清空） | `GameService.java:189-201`、`QuiverService.java:72-84` | 删掉死亡时的 `resetBonus` 调用；`resetBonus` 保留为管理员 API，改为写 Profile（不再是内存清理） |
| D2a | `ProfileService.get()` 缓存未命中直接 JDBC | 已修复 | `ProfileService.java:37-70,93-100` | 主线程只读缓存；未命中建占位对象 + 异步载入，载入完成用 `hydrateFrom` 灌进**同一实例**；未载入的占位对象禁止保存（否则把真实余额写成 0） |
| D2b | 全息榜每 30 秒在主线程查 4 次库 | 已修复 | `BoardService.java:146-180,274-320` | 定时器改 `runTaskTimerAsynchronously`；主线程只抓 `family→type` 快照，查库与拼文本在异步线程，`Component` 结果回主线程贴实体 |
| D2c | 网页 handler 用 `callSync` 把 JDBC 丢回主线程 | 已修复 | `WebConfigServer.java:844-880,962-1070,1078` | `/api/db/top`、`/api/me`、`/api/me/equip`、`/api/me/unequip` 直接在 HTTP 线程查（`SqlStorage` 本身 `synchronized`）；`callSync` 只留给必须碰 Bukkit 对象的动作 |
| D2d | `/board` 面板与 `/top` 在主线程查库 | 已修复（审计未单列） | `BoardPanelGui.java:95-131`、`RootCommand.java:528-560` | 先异步取榜单再回主线程开界面 / 发消息 |
| D3a | `applyWorldRules` 遍历 `getWorlds()` | 已修复 | `LiteBrawlPlugin.java:417-435`、`MapService.java:141-155` | 新增 `MapService.isMapWorld`，只对注册地图世界改 `doDaylightCycle`/`doWeatherCycle` |
| D3b | `ProtectionListener` 全局禁止着火/点燃/生成/破坏 | 已修复 | `ProtectionListener.java:36-40,49,59,70,84,92,102,111,135,161` | 9 个 handler 全部先判 `managed(world)`，非地图世界直接放行（**语义变化见第 5 节第 8 条**） |
| D3c | `MobCleanupService` 每 10 秒删所有世界生物 | 已修复 | `MobCleanupService.java:63-101` | `sweepAll` 只扫地图世界；`ChunkLoadEvent` 也按世界过滤 |

### B 组：漏洞

| 编号 | 标题 | 处理结果 | 涉及文件:行号 | 改法 |
|---|---|---|---|---|
| V2 | `hostAllowed` 让 bind `0.0.0.0` 远程访问必然 403 | 已修复 | `WebConfigServer.java:1157-1240`、`Settings.java:1366`、`config.yml:574-586` | 回环 + `web.allowed-hosts` 白名单 + bind 所在网卡判断；bind 全部网卡时只认**字面量 IP**（域名一律不认，避免 DNS rebinding 反向利用）；新增 `web.allowed-hosts`，默认 `[]`，注释写清远程访问要填什么 |
| V3 | `/api/set`、`/api/save` 未接 `requirePost` | 已修复 | `WebConfigServer.java:389,653` | 两个 handler 改走 `requirePost`（POST + `Sec-Fetch-Site` + `Origin`）；与 `/api/action`、`/api/reload`、`/api/file` 一致 |
| V4 | `readBody` 把"1 秒没数据"当 EOF，半份 YAML 落盘 | 已修复 | `WebConfigServer.java:303-380` | 按 `Content-Length` 精确读满；长度不符 / 超限 / 超时一律返回 `null`，调用方回 400（原提示"请求体过大"会带偏排障，一并改掉）；抽出可单测的 `readExactly` |
| V5 | 敏感值掩码按裸键名匹配，吃掉行内注释 | 已修复 | `WebConfigServer.java:445-620`（`maskSecrets:453`、`restoreMaskedSecrets:466`、`rewriteSecretValues:487`） | 按 YAML 路径（父级 key 拼接）匹配；只替换"值"这一段，缩进与行内注释原样保留；`restoreMaskedSecrets` 需要磁盘原文，签名改为 `(body, original)` |
| V6 | `stop()` 不关线程池；token 为空每请求打日志 | 已修复 | `WebConfigServer.java:53,146-158,1114-1130` | 保存 `ExecutorService` 引用，`stop()` 里 `shutdownNow()`；空 token 告警限频 60 秒 |

### C 组：其余缺陷

| 编号 | 标题 | 处理结果 | 涉及文件:行号 | 改法 |
|---|---|---|---|---|
| D4 | 邀请按队伍名反查，可能加入错误队伍 | 已修复 | `TeamService.java:91-100,176,206` | `Invite` 增加 `leader` UUID，`accept` 校验「队长仍是当初邀请者」，否则提示"该邀请已失效" |
| D5 | NPC id 用 `size()+1`，删一个再建会覆盖 | 已修复 | `NpcService.java:98,109-134,140-175,202` | 单调序号 `npcSeq`（加载时取已有 id 最大后缀）+ `nextId` 存在性检查；抽成静态方法便于单测 |
| D6 | 退出不清理按玩家维度的状态（离线仍计票） | 已修复 | `PlayerListener.java:43-56`、`VoteService.java:48` | `onQuit` 补 `antiFarm.clear` / `bounty.reset` / `combatTag.clear` / `votes.remove` |
| D7 | 扣款忽略 `takeCoins` 返回值 | 已修复（审计标待确认） | `ShopService.java:328-338` | 删掉 `getCoins()` 预检，改为 `if (!profile.takeCoins(price)) 拒绝`；核对结论：当前所有改币入口都在主线程，**不可利用**，属于拆哑弹 |
| D8 | `unload` 先移缓存再异步保存，快速重连回退数据 | 已修复（审计标待确认） | `ProfileService.java:106-125` | 改为异步保存 → 主线程确认玩家已离线 → 再 `cache.remove`；重连期间缓存仍是同一对象 |
| D9 | 无击杀者时赏金被静默吞掉 | 已修复 | `GameService.java:193-203`、`BountyService.java:78-86` | `claim` 挪进"有击杀者"分支；无击杀者走新增的 `clearStreak`（只清连杀、保留赏金） |
| D10 | `/lb reload` 与网页保存的重载语义不一致 | 已修复 | `LiteBrawlPlugin.java:386-401`、`BoardService.java:149-172`、`RotationService.java:30-72` | `reloadRuntime` 补 `maps.load()`；`BoardService.reload` 重建定时器；`RotationService.restart` 沿用剩余倒计时（周期真变了才重置） |
| D11 | 商店 `byKey` 小写键与 PDC 原值不一致 | 已修复 | `ShopService.java:76-82,117,165-166` | 商品 key 仅大小写重复时告警跳过；PDC 写入统一小写；读取端保留 `toLowerCase` 兼容旧物品 |
| D12 | 对外暴露内部可变集合 | 部分修复（1 项核实无需修复） | `TeamService.java:80`、`BoostService.java:251`、`MapService.java:158` | 三处改为 `unmodifiableSet` / `List.copyOf` / `unmodifiableMap`；`Profile.isDirty` 的 `volatile` 读**核实后无需改**（最坏只是多看/少看一次脏标记，下一次存档会补齐） |
| D13 | `Cosmetic.price()` 是死配置 | 已修复 | `config.yml:525-529`、`CosmeticService.java:75-81` | 删掉模板里 8 处 `cosmetics.items.*.price`，注释写明"售价只认 `shop.items`"；已有配置残留时启动告警指明位置 |
| D14 | 即死方块把创造模式永久切成生存 | 已修复 | `LethalBlockService.java:41,110-152`、`LiteBrawlPlugin.java:455` | 记录原 GameMode，死亡重生（`PlayerRespawnEvent` MONITOR）或 2 tick 兜底后还回去；主类注册该 listener |

### D 组：用户本轮新报的两个地图问题

| 编号 | 标题 | 处理结果 | 涉及文件:行号 | 改法 |
|---|---|---|---|---|
| D-a | 创建地图后不把创建者传送到该地图 | 已修复 | `RootCommand.java:162-200,255-290` | `create` 返回 `CreateResult(error, map)`；创建成功后：有出生点 → 传送到出生点；没有 → 传送到该世界的默认出生点并**明确提示坐标 + 下一步命令**（不静默失败）；控制台执行只发消息不传送；顺带对新世界调一次 `applyWorldRules()` |
| D-b | 同一世界内无法配置多张地图 | 已修复 | `MapService.java:200-255,271-330`、`RootCommand.java:88,300-325,1240-1250` | 删掉 `byId(dir)` 的去重拒绝：id 自动加后缀（`<目录>_2`、`_3`…），`world` 仍是同一世界；`/map setspawn` 改为按"玩家所在地图世界"落点，并新增 `/map setspawn <地图id>` 显式指定（含 tab 补全），避免多图同世界时写到别人身上 |

---

## 3. 数据库与配置的兼容性

### 3.1 D1 的迁移路径（不需要清库）

`SqlStorage.createTable()` 现在是一串语句（`schemaStatements`），每次启动都会执行，`ALTER TABLE` 的"列已存在"错误被吞掉：

```sql
ALTER TABLE <表> ADD COLUMN pending_items VARCHAR(4096) NOT NULL DEFAULT ''
ALTER TABLE <表> ADD COLUMN quiver_bonus INT NOT NULL DEFAULT 0
```

- **SQLite 与 MySQL 通用**（`ADD COLUMN ... NOT NULL DEFAULT` 两边语法一致，`VARCHAR(4096)` 在 SQLite 里不存在长度限制，MySQL 8 下 4096×4 字节不触碰行大小上限）。
- **老数据不受影响**：新列默认值就是"没买过 / 没有待发放"，玩家已有硬币、经验、外观、`settings` 原样保留；`CREATE TABLE IF NOT EXISTS` 对已有表不做任何事。
- **可重复执行**：每次启动都会跑一遍，重复 `ALTER` 只报"列已存在"，被忽略。
- **已被测试覆盖**：`SqlStorageMigrationTest` 用**生产代码里的同一批 SQL**（`SqlStorage.schemaStatements` / `insertSql`）对着真 SQLite（`jdbc:sqlite::memory:`）建一张 1.0.4 结构的老表、写入老数据、跑两遍迁移，断言：老行还在、`coins/experience/cosmetics/settings` 未变、新列取默认值、UPSERT 不插出第二行、12 列 = 12 个占位符。
- 备份不受影响：`VACUUM INTO` 与 `tools` 下的备份逻辑不碰列定义。

### 3.2 新增配置项

| 配置项 | 默认值 | 位置 | 说明 |
|---|---|---|---|
| `web.allowed-hosts` | `[]`（空列表 = 只允许本机回环） | `config.yml:585` | `Host` 头白名单。远程用域名或经 NAT/反代访问时必须填实际访问用的域名/IP，否则 `403 Host 不受信任` |

- 读取方式是 `plugin.getConfig().getStringList(...)`（`Settings.webAllowedHosts()`），**不写进 `Settings.reload()` 的必读列表**，所以旧 `config.yml` 里没有这一项时返回空列表，不报错、不影响启动。
- `config.yml` 里 `web.bind` 的注释已更新为"改 0.0.0.0 + 配 allowed-hosts"两条要求；本地用 Python YAML 解析验证过整份模板（30 个顶层键、`cosmetics.items` 8 项齐全）。
- 删除的是**模板**里的 `cosmetics.items.*.price`（死配置）。已上线的服不会自动改配置，所以额外在 `CosmeticService.load` 检测到该键时打一条 warning，指向 `shop.items`。

---

## 4. 构建与测试的真实结果

基线（改动前，同一工作树）：

```
$ mvn test
[INFO] Tests run: 27, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

改完后：

```
$ mvn -q -DskipTests package
EXIT=0
（无输出即无错误）

$ mvn -DskipTests package
[INFO] Replacing ...\target\LiteBrawl-1.0.4-Release.jar with ...-shaded.jar
[INFO] BUILD SUCCESS
[INFO] Total time:  3.572 s

target\LiteBrawl-1.0.4-Release.jar  18.01 MB
```

```
$ mvn test
[INFO] Running com.litebrawl.data.PeriodTest
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0
[INFO] Running com.litebrawl.data.ProfileConcurrencyTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0
[INFO] Running com.litebrawl.data.ProfilePurchasePersistenceTest
[INFO] Tests run: 7, Failures: 0, Errors: 0, Skipped: 0
[INFO] Running com.litebrawl.data.ProfileSerializationTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0
[INFO] Running com.litebrawl.data.SqlStorageMigrationTest
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0
[INFO] Running com.litebrawl.hotfix.HotfixPathTest
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0
[INFO] Running com.litebrawl.npc.NpcIdTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
[INFO] Running com.litebrawl.util.MsgReplaceTest
[INFO] Tests run: 7, Failures: 0, Errors: 0, Skipped: 0
[INFO] Running com.litebrawl.web.SecretMaskTest
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0
[INFO] Running com.litebrawl.web.WebBodyReaderTest
[INFO] Tests run: 7, Failures: 0, Errors: 0, Skipped: 0
[INFO] Results:
[INFO] Tests run: 55, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

新增 5 个测试类 28 个用例（27 → 55），全部是纯逻辑、不依赖服务端运行时：

| 测试类 | 用例 | 覆盖 |
|---|---|---|
| `ProfilePurchasePersistenceTest` | 7 | D1 持久化往返：待发放物品序列化/读回/取走一次即清空/脏数据容错、扩容往返与非负、`hydrateFrom` 灌入占位对象、新玩家可入库 |
| `SqlStorageMigrationTest` | 3 | D1 迁移：老 SQLite 库补列后数据完好、生产 INSERT 语句 12 参数对齐、UPSERT 不产生重复行 |
| `WebBodyReaderTest` | 7 | V4：长度一致/截断/超限/无长度/空正文/已超时 |
| `SecretMaskTest` | 6 | V5：掩码保留缩进与行内注释、按路径还原、用户改过的值不被覆盖、注释行不算配置、Host 只认字面量 IP |
| `NpcIdTest` | 5 | D5：不复用被删 id、跳过已占用序号、类型互不影响、重启后缀解析、脏 id 容错 |

没有为了让测试通过而放宽任何断言；`SecretMaskTest` 第一轮红了 3 条，是**断言写错**（原文 `password: "s3cr3t"` 带引号，正确行为就是原样还回带引号的值），改的是断言不是实现。

---

## 5. 遗留问题

1. **V1 未修（按任务范围）**：`hotfix/`（`HotfixLoader` 的 `auto-load`、`console:`/`cmd-as:` 动作、`URLClassLoader` 加载）零改动。本轮只保证没碰它，签名校验与默认关闭留给后续 hotfix 专项。
2. **D2 的架构部分没做**：`SqlStorage` 仍是单连接 + 全方法 `synchronized`。本轮做到"主线程不再等库"，但如果 MySQL 在远端且延迟高，**异步存档线程之间仍会排队**（不卡 TPS，影响的是存档延迟）。建议后续单独做：HikariCP（2 条连接，读/写分离）或把 `synchronized` 收敛到写路径。
3. **没有做真实服务器启动验证**：本轮验证到"编译 + 单测 + 真 SQLite 迁移"。把 jar 放进 Paper 起服需要写到工作树之外（`test-server/plugins`），按执行约定未擅自操作。建议上线前在一台测试服按此顺序过一遍：① 用**旧** `litebrawl.db` 起一次，确认日志出现"存储已连接"且 `/stats` 余额正确；② `/shop` 买一件普通道具 → 直接 `stop` 服务器 → 重启确认进战场能收到；③ 买一次箭袋扩容 → 死一次 → 确认上限没掉；④ 站到竹马赛克上确认 op 账号死后回到创造模式。
4. **D 组第二个问题按"同一世界无法注册第二张图"修的**：代码里对应的就是 `MapService.create` 里的 `byId(dir)` 去重拒绝（同一世界第二次 `/maps create` 直接返回"该世界已经创建过地图了"）。另一种可能含义——"同一世界多图时出生点互相覆盖"——在修复前**根本走不到**（第二张图建不出来），但它是修完第一层后立刻会遇到的第二层问题，所以一并处理了：`setSpawn` 改为按玩家所在世界落点，并新增 `/map setspawn <地图id>` 显式指定。剩下的真实限制：**`/map scan` 只能扫当前激活的地图**（`MapService.scanActive` → `scanner.scan(active)`），同一世界两张图要分别 `scan` 时，必须先 `/maps select` 切到目标图再扫；会让全员回大厅一次。如果要彻底无缝，需要给 `/map scan` 也加 id 参数（本轮未做，避免一次性铺太大）。
5. **商店待发放物品的"至多一次"语义**：`consumePending` 是"取出 → 立即落库 → 再塞进背包"。极端情况下（取出并落库后、塞进背包前进程被杀）玩家会丢这一件；反过来的"至少一次"会在崩溃时重复发放。这里按"不重复刷物品"选了前者，正常重启/停服不会触发这个窗口。
6. **`ProfileService.get()` 的占位返回值**：进服后的极短窗口内（异步载入完成前）余额/经验显示为 0，随后自动刷新；这段时间内**禁止购买**（`ShopService.purchase` 有 `isHydrated()` 守卫，提示"数据还在加载"），避免扣款被载入覆盖。如果数据库完全不可用，商店会一直提示加载中——这是有意的 fail-closed。
7. **未做但已确认无害的项**：`Profile.isDirty()` 的非同步读（`volatile` 足够，见 D12）、`MapService.resetScanner()` 等死代码（保持原样，不在"修好这一条"范围内）、`cosmetics.items.*.price` 在既有服务器上的残留（用启动 warning 引导，不擅自改用户配置）。
8. **D3 带来的运行语义变化（须知）**：保护类事件（破坏/放置/液体/着火/点燃/蔓延/生物生成/伤害规则/丢弃物品）以及时间天气规则，现在**只对 `maps.yml` 里登记过的世界生效**。含义是：
   - 如果大厅世界不是任何一张地图的世界，它现在**不再受保护**（玩家能挖能放、时间会走）。本插件的默认玩法里大厅就在激活地图世界内（`prepareLobby` → `activeSpawn()`），所以正常部署不受影响；
   - 全新安装、还没 `/maps create` 之前，任何世界都不再被接管（之前是全部接管）。这正是 D3 想要的方向，但升级后要确认"大厅不在地图世界里"这种部署是否还需要额外的保护世界配置——本轮没有新增这类配置项，避免超出修复范围。

---

## 6. 改动清单（便于复核）

25 个文件被修改，5 个测试文件新增；`hotfix/`、`pom.xml`、依赖版本、代码风格均未改动；未执行 `git commit` / `push` / `merge`。

```
src/main/java/com/litebrawl/LiteBrawlPlugin.java      世界规则作用域、reload 补 maps.load、注册 lethal 监听
src/main/java/com/litebrawl/Settings.java             web.allowed-hosts
src/main/java/com/litebrawl/board/BoardPanelGui.java   榜单面板异步取数
src/main/java/com/litebrawl/board/BoardService.java    定时刷新异步化、reload 重建定时器
src/main/java/com/litebrawl/boost/BoostService.java    schedules() 返回不可变副本
src/main/java/com/litebrawl/command/RootCommand.java   建图后传送、setspawn 指定 id、/top 异步
src/main/java/com/litebrawl/cosmetic/CosmeticService.java  死配置告警
src/main/java/com/litebrawl/data/Profile.java          pendingItems / quiverBonus / hydrated
src/main/java/com/litebrawl/data/ProfileService.java   主线程零 JDBC、unload 顺序
src/main/java/com/litebrawl/data/SqlStorage.java       新列 + 迁移语句 + 生产 SQL 抽出
src/main/java/com/litebrawl/game/BountyService.java    clearStreak
src/main/java/com/litebrawl/game/GameService.java      赏金归属、死亡不再清扩容
src/main/java/com/litebrawl/game/LethalBlockService.java  恢复原 GameMode
src/main/java/com/litebrawl/game/MobCleanupService.java   只清地图世界
src/main/java/com/litebrawl/game/QuiverService.java    扩容读写 Profile
src/main/java/com/litebrawl/listener/PlayerListener.java  退出清理按玩家状态
src/main/java/com/litebrawl/listener/ProtectionListener.java  按世界过滤
src/main/java/com/litebrawl/map/MapService.java        isMapWorld、多图 id、setSpawn 目标
src/main/java/com/litebrawl/map/RotationService.java   reload 保留倒计时
src/main/java/com/litebrawl/npc/NpcService.java        NPC id 单调递增
src/main/java/com/litebrawl/shop/ShopService.java      待发放持久化、扣款原子、key 大小写
src/main/java/com/litebrawl/team/TeamService.java      邀请校队长、清理过期、只读成员
src/main/java/com/litebrawl/vote/VoteService.java      remove(uuid)
src/main/java/com/litebrawl/web/WebConfigServer.java   请求体、掩码、Host、requirePost、线程池、去 callSync
src/main/resources/config.yml                         allowed-hosts、bind 注释、删死配置

src/test/java/com/litebrawl/data/ProfilePurchasePersistenceTest.java   （新）
src/test/java/com/litebrawl/data/SqlStorageMigrationTest.java          （新）
src/test/java/com/litebrawl/web/WebBodyReaderTest.java                 （新）
src/test/java/com/litebrawl/web/SecretMaskTest.java                    （新）
src/test/java/com/litebrawl/npc/NpcIdTest.java                         （新）
```
