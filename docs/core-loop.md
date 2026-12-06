# 一局的闭环：连杀阶梯 / 自动再进场 / 战斗结算 / 观战

分支 `feat/core-loop`（基线 `fix-audit` @ `c618105`）。四个功能对应调研文档
`docs/feature-research.md` 的 S1、S4、M2、M1（该文件留在主工作目录、未随本分支提交），
全部只用现有 API 实现，没有新增依赖。

## 0. 总览

| 功能 | 总开关 | 默认 | 依赖的服务端行为 |
|---|---|---|---|
| 连杀阶梯 + 多杀 + 首杀 | `killstreak.enabled` | `true` | 无（纯内存计数 + 播报） |
| 死亡后自动再进场 | `respawn.auto.enabled` | `false` | 延迟任务（Bukkit scheduler） |
| 战斗结算 | `settlement.enabled` + `settlement.mode` | `true` / `CHAT` | 无（纯内存统计） |
| 死亡后观战 | `spectate.enabled` | `false` | spectator 模式 + 超时任务 |

**生效范围**：四项都以 `MapService.isMapWorld(player.getWorld())` 为前提——
`maps.yml` 里没登记过的世界（例如单独开的生存世界、或大厅不在地图世界里时的大厅）
不会触发任何播报、传送或观战。这与 D3 之后「世界级副作用只作用于地图世界」的口径一致。

**互斥关系**：`respawn.auto` 与 `spectate` 都接管「死亡之后去哪」，
同时开启时**自动再进场优先**（`SpectateService.offer` 直接返回 false），
因为「刚进观战就被拉进战场」是明显的错乱状态。

---

## 1. 连杀阶梯 + 多杀 + 首杀（S1）

### 行为

- **首杀**：本局（本次生命）第一杀 = 连杀 1，走 `killstreak.tiers.1` 的文案。
- **阶梯**：连杀达到 `3 / 5 / 10 / 15 / 20` 各有独立文案与音效，阶梯本身写在
  `messages.yml` 的 `killstreak.tiers.<杀数>` 下，加一级只需要加一个键。
- **多杀**：`killstreak.multikill-window-seconds`（默认 5 秒）内连续击杀，
  第 2/3/4 个目标分别出「双杀 / 三杀 / 四杀」（`multikill.tiers.2/3/4`）。
  窗口按「上一次击杀的时间戳」计算，间隔**严格超过**窗口才重新开始数。
- **分级播报（防刷屏）**：
  - 杀数 `< killstreak.broadcast-from`（默认 5）→ 只发给击杀者本人；
  - 杀数 `>= broadcast-from` → 全服广播（并写控制台）；
  - 杀数 `>= killstreak.title-from`（默认 10）→ 额外给击杀者发一次 Title；
  - 多杀的广播线单独用 `multikill.broadcast-from`（默认 3：双杀只给自己看）。
- **旧行为兼容**：把 `killstreak.enabled` 设为 false，会退回旧版
  「每 `streak.every` 杀全服广播一句 `streak.message`」。
- 连杀计数**独立于赏金**：赏金的连杀会被 `bounty.enabled` 与反刷分因子影响，
  拿它当阶梯计数会出现「关了赏金就没有连杀播报」，所以这里自己数一份。
  同理，连杀阶梯**不受反刷分因子约束**（纯展示），赏金金额仍然受约束。

### 配置项与默认值

`config.yml`（`config.yml:385`）：

| 键 | 默认 | 说明 |
|---|---|---|
| `killstreak.enabled` | `true` | 总开关 |
| `killstreak.multikill-window-seconds` | `5` | 多杀窗口（1–30） |

`messages.yml`（`messages.yml:31`、`messages.yml:49`）：

| 键 | 默认 |
|---|---|
| `killstreak.broadcast-from` | `5`（0 = 全部全服） |
| `killstreak.title-from` | `10`（0 = 关闭 Title） |
| `killstreak.sound` | `entity.player.levelup` |
| `killstreak.title` / `killstreak.subtitle` | `<red><bold>%streak% 连杀</bold></red>` / `<gray>%player%</gray>` |
| `killstreak.tiers.1/3/5/10/15/20` | 首杀 / 开始连杀 / 已经连杀 / 势不可挡 / 杀戮机器 / 战神 |
| `multikill.broadcast-from` | `3` |
| `multikill.sound` | `entity.player.attack.crit` |
| `multikill.message` | `<gold>%player%</gold> … <white>%streak% 连杀</white>` |
| `multikill.tiers.2/3/4` | 双杀 / 三杀 / 四杀 |

音效用字符串 key（如 `entity.player.levelup`）而不是 `Sound` 枚举：
枚举在服务端升级时会改名/删项，字符串写错最多是没声音，不会编译失败也不会中断播报。

### 代码落点

| 位置 | 作用 |
|---|---|
| `game/KillstreakService.java:40` | `onKill`：计数 + 多杀 + 跳阶梯播报 |
| `game/KillstreakService.java:83` | `announceTier`：分级广播 / Title / 音效 |
| `game/KillstreakService.java:100` | `announceMultiKill`：双杀/三杀/四杀 |
| `game/MultiKillWindow.java` | 纯逻辑多杀窗口（可单测） |
| `game/GameService.java:280-288` | 击杀结算里调用 `killstreak.onKill`（`:281`），并保留旧行为分支 |
| `game/GameService.java:320-321` | 死亡时清空连杀与多杀链 |
| `chat/MessageService.java:86` | 读阶梯文案 / 阈值 / Title / 音效 |
| `util/SoundFx.java` | 按字符串 key 播音效 |

### 边界

- 死亡（`killstreak.onDeath`）清空连杀与多杀链；退出服务器清空（`GameService.quit`）。
- 播报只在击杀者所在地图世界判定；在大厅误伤（正常情况下被 CombatListener 取消）不会触发。
- 音效 / Title 都包在 try-catch 里：文案格式写坏不影响聊天播报。

---

## 2. 死亡后自动再进场（S4）

### 行为

- 默认**关闭**。开启后：死亡 → `respawn.auto.delay-seconds` 秒 → 走一次
  `GameService.start`（随机出生点 + `protection.seconds` 的入场保护照旧）。
- 死亡时给玩家一句倒计时提示（`messages.yml → respawn.auto-scheduled`），
  并保留两条手动路径：**右键「开始」物品 / `/start`** 立刻进场，**`/spawn` 或返回大厅物品** 放弃这次自动进场。
- 延迟期间：死亡 → 原生重生 → `prepareLobby`（回大厅出生点、发大厅物品），
  然后在计时到点时直接进场。玩家在这 3 秒里仍可正常操作大厅物品。

### 配置项与默认值

`config.yml`（`config.yml:393`）：

| 键 | 默认 | 说明 |
|---|---|---|
| `respawn.auto.enabled` | `false` | 总开关 |
| `respawn.auto.delay-seconds` | `3` | 延迟秒数（0–60，0 = 下一 tick） |

### 代码落点

| 位置 | 作用 |
|---|---|
| `game/AutoRespawnService.java:50` | `schedule`：排程 + 发令牌 |
| `game/AutoRespawnService.java:65` | `fire`：令牌校验 → 在线 / 非死亡 / 仍在地图世界 → `start()` |
| `game/AutoRespawnService.java:80,91` | `cancel` / `cancelAll` |
| `game/PendingRespawns.java` | 纯逻辑令牌表（可单测） |
| `game/GameService.java:331` | 死亡结算末尾排程并提示 |
| `game/GameService.java:103` | 手动开始先取消待执行任务 |
| `game/GameService.java:42-47` | 回大厅统一收口（清观战/待观战状态） |
| `listener/PlayerListener.java:65` | 被踢时提前取消 |
| `game/LobbyService.java:28`、`command/RootCommand.java:572` | 主动回大厅取消 |
| `LiteBrawlPlugin.java:439` | 切图时 `cancelAll` |
| `LiteBrawlPlugin.java:319` | 插件 disable 时 `cancelAll` |

### 边界（全部有测试覆盖的取消路径）

- **退出服务器 / 被踢**：`PlayerListener.onQuit → GameService.quit` 与 `onKick` 各取消一次（幂等）。
- **切图**：`afterMapSwitch` 先 `cancelAll`，再把所有人送回大厅。
- **插件 disable**：`onDisable` 第一件事就是 `cancelAll`，不给「卸载后还传送」留口子。
- **延迟内主动回大厅**：`/spawn` 与返回大厅物品都会 `cancel`；玩家回到大厅后不会在几秒后被拽回战场。
- **重复排程**：同一玩家再死一次（例如被拉起来又死）会作废旧令牌，只有最后一次能执行。
- **只会传送一次**：任务回调里必须令牌匹配；即使任务已经在调度队列里，取消后也不会执行。

---

## 3. 战斗结算（M2）

### 行为

- 死亡时给死者一份本局统计：造成伤害、受到伤害、击杀、命中次数、最长连击、存活时长、
  本局获得 / 花掉的硬币，以及击败他的玩家。
- 呈现方式可配：`CHAT`（默认，三行聊天消息）/ `GUI`（同样的三行 + 一个箱子面板）/
  `OFF`（只统计不显示）。
- **纯内存**：不落库、不进 `Profile`。死亡时 `finish`（取走并标记结束），
  退出时 `clear`，切图与 disable 时 `clearAll`。没有「上一局的数字串到下一局」的路径。

### 统计口径（写死，别处不要各算各的）

| 指标 | 口径 |
|---|---|
| 造成伤害 / 受到伤害 | 只统计**玩家对玩家**的 `EntityDamageByEntityEvent#getFinalDamage()`，即护甲、附魔、抗性结算后真正扣掉的血量，**含吸收护盾吃掉的部分**；暴击加成已经被 `CombatListener` 还原后再计入 |
| 不计入的伤害 | 环境伤害（岩浆、摔落、窒息、即死方块）、假人（僵尸）造成的伤害、被保护/取消的伤害事件 |
| 击杀 | 只统计玩家击杀玩家；**杀假人不计**（假人走的是 `EntityDeathEvent`，不是玩家死亡） |
| 命中次数 | 成功结算的 PvP 伤害事件数（一次事件 = 1 命中，横扫被禁用所以不会一次打多人） |
| 最长连击 | 连续命中次数；**自己挨打即断连**，或距上次命中超过 3 秒断连（`RoundStats.DEFAULT_COMBO_WINDOW_MILLIS`） |
| 存活时长 | 从 `start()`（进场）到死亡，格式 `m:ss` |
| 本局硬币 | 按插件自己的发币 / 扣币入口分别累计成「获得 / 花掉」；杀假人得到的硬币算收入，商店购买算支出，箭袋退款会冲回。管理员用命令直接改余额**不会**出现在结算里 |
| 假人 | 伤害 / 击杀 / 命中都不计；只有击杀假人拿到的硬币计入收入（它确实进了钱包） |

### 配置项与默认值

`config.yml`（`config.yml:401`）：

| 键 | 默认 | 说明 |
|---|---|---|
| `settlement.enabled` | `true` | 总开关（关闭后仍然会 `finish` 掉内存记录） |
| `settlement.mode` | `CHAT` | `CHAT` / `GUI` / `OFF`（非法值启动时告警并按 `CHAT`） |

`messages.yml`（`messages.yml:62`）：

| 键 | 默认 |
|---|---|
| `settlement.title` | `<dark_gray>—— 本局结算 ——</dark_gray>` |
| `settlement.lines` | 3 行；占位符 `%dealt% %taken% %kills% %hits% %combo% %survived% %earned% %spent% %killer%` |

### 代码落点

| 位置 | 作用 |
|---|---|
| `game/RoundStats.java` | 单局统计与口径注释（可单测） |
| `game/RoundStatsBook.java` | 按玩家持有 + 三种出口（finish/clear/clearAll） |
| `game/SettlementService.java:41` | `begin`：进场开新一局 |
| `game/SettlementService.java:65` | `recordDealt` / `recordTaken` / `recordKill` / `recordCoins` |
| `game/SettlementService.java:104` | `finish`：取走并标记结束 |
| `game/SettlementService.java:112` | `report`：聊天播报 + 可选 GUI |
| `game/SettlementService.java:134` | `render`：聊天与 GUI 共用同一份渲染，数字不会两处不一致 |
| `game/SettlementGui.java` | 箱子面板（独立 `InventoryHolder`，点击/拖拽一律取消） |
| `listener/CombatListener.java:69` | 唯一的伤害入口 |
| `game/GameService.java:233-234` | 击杀收入（`recordKill` / `recordCoins`） |
| `game/GameService.java:257` | 赏金领取收入 |
| `game/GameService.java:308` | 助杀收入 |
| `bot/BotService.java:399` | 杀假人收入 |
| `shop/ShopService.java:340,355` | 购买支出与退款 |

### 边界

- GUI 在死亡后 20 tick 才打开（死亡界面上开箱子会被服务端关掉）；玩家已离线则跳过。
- 非地图世界的死亡也会 `finish`（防止内存里留下一条永远不会清掉的记录），但不播报。
- 数字格式：伤害保留 1 位小数（`Locale.ROOT`，不会出现逗号小数点）。

---

## 4. 观战（M1）

### 行为

- 默认**关闭**。开启后：死亡不再直接回大厅，而是等重生后切成 `SPECTATOR`，
  传回死亡点，默认锁定击杀者视角（`spectate.follow-killer: false` 则自由飞行）。
- **出口**：`/spawn`（或返回大厅物品，如果拿得到）回大厅；或到 `spectate.seconds`
  自动退出回大厅。进入观战时聊天里会给一句提示（含 `/spawn`）。
- 击杀者已经离线 / 不在战场时自动降级为自由飞行。

### 配置项与默认值

`config.yml`（`config.yml:410`）：

| 键 | 默认 | 说明 |
|---|---|---|
| `spectate.enabled` | `false` | 总开关 |
| `spectate.seconds` | `30` | 观战时长（5–600），到点自动回大厅 |
| `spectate.follow-killer` | `true` | 默认锁击杀者视角 |

`messages.yml`（`messages.yml:73`）：`spectate.entered-follow` / `spectate.entered-free` / `spectate.timeout`。

### 代码落点

| 位置 | 作用 |
|---|---|
| `game/SpectateService.java:63` | `offer`：死亡时登记（与 `respawn.auto` 互斥） |
| `game/SpectateService.java:85` | `activate`：重生后切 spectator、传送、锁视角、排超时 |
| `game/SpectateService.java:139` | `expire`：超时回大厅 |
| `game/SpectateService.java:155,172` | `exitState` / `cancelAll` |
| `game/SpectateRegistry.java` | 纯逻辑观战状态表（可单测） |
| `game/GameService.java:340-346` | `onRespawn`：观战优先，否则回大厅 |
| `game/GameService.java:42-47` | `prepareLobby` 统一清观战状态（`/spawn`、返回大厅、切图、进服都走这里）|
| `listener/PlayerListener.java:65` | 被踢时清理 |
| `bot/BotService.java:268` | 假人不锁定观战者（`isPlaying` 之外的显式兜底） |

### 观战者的三条硬要求（已核对）

| 要求 | 落实 |
|---|---|
| 不计入存活人数 | `%alive%` / `/lb status` 都是 `stream().filter(game::isPlaying).count()`；死亡时已 `playing.remove`，观战者不在集合里 |
| 不能被假人锁定 | `BotService.targetPlayers` 只锁 `isPlaying` 的玩家，另加 `GameMode.SPECTATOR` 显式跳过 |
| 不触发即死方块 | `LethalBlockService.java:63` 已有 `player.getGameMode() == GameMode.SPECTATOR` 跳过；本轮确认无需改动 |

### 边界

- **退出服务器 / 被踢**：`GameService.quit` → `spectate.cancel`，状态与超时任务一起清。
- **切图**：`afterMapSwitch` → `cancelAll`，随后每人 `prepareLobby` 复位。
- **死亡玩家重进 / 重进战场**：`onJoin → prepareLobby` 与 `/start` 都会 `exitState`，
  `/start` 还会把 `SPECTATOR` 改回 `SURVIVAL`（否则会以「隐形幽灵」进场）。
- **插件 disable**：`onDisable` → `cancelAll`。
- 观战者死亡标记：死亡时清 `combatTag`，否则 `/spawn` 会被「战斗中无法回城」挡住 15 秒，
  `/spawn` 这个唯一出口就废了。
- **出口为什么是命令而不是物品**：spectator 模式拿不了物品、右键也不生效（原版限制），
  所以退出入口做成 `/spawn`（不需要权限、`plugin.yml` 里没有 permission 限制）+ 超时自动退出。
  如果以后要图形化出口，需要额外的「点击聊天文本 / 命令面板」，本轮不做。

---

## 5. 配置与兼容性

- 新增 `config.yml` 项全部自带默认值，`Settings.reload()` 里用 `getXxx(path, default)` 读，
  旧配置文件不会报错；网页表单（`resources/web/index.html`）也加了「一局闭环」分组，
  表单提交只 `set` 自己认识的路径，不会删掉新键。
- 新增 `messages.yml` 键全部随 `MessageService.mergeDefaults()` 在启动时补默认值，
  不覆盖用户已有文案；老服务器不需要手改文件，想看新键可以删文件让它重建。
- 没有任何新依赖、没有改 `pom.xml`；`hotfix/` 已在 v1.1.0 整体移除（本文写作时它还在，
  本条只声明当时没有动过它）。

## 6. 测试

新增 30 个用例（55 → 85），覆盖任务要求的四条：

| 测试类 | 数量 | 覆盖 |
|---|---|---|
| `game/MultiKillWindowTest` | 7 | 窗口内 1/2/3、边界（等于窗口仍算）、超窗口重置、窗口时长每次传入、`chain()`、玩家隔离、清理 |
| `game/RoundStatsBookTest` | 6 | 累计、`finish` 取走即清并幂等、退出清理、重复进场重置、`clearAll`、组合窗口可配 |
| `game/RoundStatsTest` | 6 | 伤害累计与忽略非正数、连击窗口、挨打断连、硬币收入/支出分开、存活时长冻结、负值夹 0 |
| `game/PendingRespawnsTest` | 6 | 排程/消费一次、取消后令牌失效、重复排程只留最后一次、玩家隔离、`clear`、null 安全 |
| `game/SpectateRegistryTest` | 5 | 进入/退出幂等、只挑到期且挑完移除、`clear`、重复进入刷新、null 安全 |

`mvn -o test`：`Tests run: 85, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`。

## 7. 已知限制（只能上服确认或明确的取舍）

1. **游戏内行为未做运行时验证**：本轮按要求没有启动测试服（`test-server` 可能被别的任务占用），
   验证只做到编译 + 单元测试 + 构建。spectator 的相机锁定、Title 观感、
   箱子面板在死亡界面上的实际表现都需要上服确认。
2. **观战默认关闭**：它替代了「死亡即回大厅」的既有节奏，默认开启会改变所有老服的死亡体验，
   所以做成显式 opt-in；`respawn.auto` 同理（任务要求默认 false）。
3. **观战与自动再进场互斥**：同时开会走自动再进场，观战不会发生。这是为了避免
   「观战 1 秒后被拉进战场」的错乱；要做成「先观战 10 秒再自动进场」需要一套新的状态机，本轮不做。
4. **连杀阶梯不受反刷分约束**：A/B 互刷可以刷出高连杀文案（纯展示，不给钱），
   赏金与击杀奖励仍然按 `anti-farm` 衰减。要堵需要把「同一目标短时间重复击杀」也计入阶梯判定，
   会连带让真实的 1v1 二连杀不算双杀，取舍见 S1 的说明。
5. **结算的硬币是「插件入口记账」**：管理员 `/lb coins give` 之类直接改余额的操作不会进结算，
   因此结算的硬币合计与钱包变化在管理员干预时会对不上；平时只走击杀/助杀/商店时是一致的。
6. **GUI 模式的箱子在死亡后 1 秒打开**：如果玩家在这 1 秒内退出或进场，箱子不会出现（聊天消息已经发了）。
7. **`settlement.mode: GUI` 的界面不做持久化**，也不跟随玩家：关掉就没了，重新打开需要再死一次。
