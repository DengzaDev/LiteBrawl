# LiteBrawl 功能调研：还能加什么

> 取证日期：2026-12-06。范围：LiteBrawl `origin/main`（`dff4c24`）+ 同类 Bukkit/Paper 竞技与小游戏插件 + 主流 brawl / FFA / practice / duel 服务器现行玩法。
> 原则：插件能力以各资源页/仓库 README 的原文为准；页面没写的一律标「未核实」，不按记忆补。价格与版本随时会变，落地前请再看一眼页面。
> 本文只做调研与建议，不改产品代码；已知缺陷引用仓库根目录 `AUDIT-REPORT.md` 的编号（D1/D2/D3…）。

---

## 0. 结论

**最值得补的三个方向，按顺序：**

1. **把「一局」的闭环补满：死亡后自动再进场 + 战斗结算 + 连杀阶梯反馈。**
   LiteBrawl 现在死亡就回大厅、必须再点一次「开始」，中间的断点把「再来一把」的冲动消耗掉了；而这三件事都能复用已有的 `GameService.handleDeath`、`CombatService` 伤害归属、`messages.yml`，几乎不需要新数据表。这是**留存收益 / 工程量**比值最高的一组。

2. **先修 D1（付费内容只存内存）再谈任何「攒东西」的玩法。**
   商店 pending 与箭袋 bonus 重启即丢（`AUDIT-REPORT.md` D1），意味着现在加「每日任务奖励」「赛季奖励」「成就奖励」都会踩同一个坑：玩家拿到了、重启没了。任何需要落库的正反馈系统，都应该排在 D1 之后。

3. **做「对外生态接口」而不是继续堆内置功能：PlaceholderAPI 扩展 + Discord 播报 + 公开战绩页。**
   这三件事都不改变玩法，却直接降低管理员工作量（TAB/菜单/榜单/公告不用再手搓），并让现有数据被外部消费。代价是必须先解决 D2（主线程 JDBC + 单连接），否则每 tick 读一次占位符就会把主线程拖住。

一句话：**近期做「循环」，中期做「目标」，远期才考虑「模式」。** 排队、匹配、回放、通行证这些都属于「重写定位」，不在这一轮。

---

## 1. 调研方法与边界

- 现状部分：读 `README.md`、`resources/config.yml`（含注释）、`plugin.yml`、`command/RootCommand.java`、`service` 层与 listener，并用 grep 确认「没有」的能力（`queue` / `season` / `elo` / `discord` / `PlaceholderAPI` / `report` 均为 0 命中）。
- 外部部分：搜索插件资源页与仓库 README，记录**页面原文**里的价格、测试版本、最后更新时间；服务器侧记录现行玩法（Hypixel The Pit、Minemen Club）。
- SpigotMC 链接统一用 `https://www.spigotmc.org/resources/<id>` 短形式（搜索索引给出的 slug 常与真实资源不匹配，用 ID 最稳）。
- 明确区分三类表述：**已核实**（页面写了）、**未核实**（页面没写，我标出来）、**推测**（我的判断，标「推测」）。

---

## 2. 现状：LiteBrawl 已经有的玩法与系统

一行一条，只列「有什么」，细节见 README。

| # | 系统 | 现状要点 | 代码落点 |
|---|---|---|---|
| 1 | 随机出生点 | 读地图里**已存在**的绿宝石块，插件不放方块；`/map scan` 主线程分帧扫描并缓存到 `maps.yml` | `map/EmeraldScanner`、`MapService` |
| 2 | 固定装备 | 铁甲/铁剑/力量 I 弓/4 箭/64 牛排，全部不可损坏；`kit-layouts` 三套预设 + 玩家自定义槽位 | `game/KitService`、`Settings.KitLayout` |
| 3 | 箭袋 | 射出后 5 秒补 1，上限 4（商店可 +2）；满袋禁拾取，落地 3 秒清除 | `game/QuiverService`、`game/ArrowService` |
| 4 | 即死方块 | 竹马赛克及台阶/楼梯变体，0.25 秒轮询（站桩也判定），对假人生效，可给 bypass 权限 | `game/LethalBlockService` |
| 5 | 世界规则 | 禁破坏/放置/流动/火焰蔓延、岩浆免伤、不刷怪 + 清旧怪、禁掉落物、收玻璃瓶、冻结昼夜与天气 | `listener/ProtectionListener`、`MobCleanupService` |
| 6 | 战斗手感 | 拉高 `GENERIC_ATTACK_SPEED` 做 1.8 连点、击退倍率、战斗标记 15 秒（禁 `/spawn`、回大厅、开商店） | `GameService`、`combat/CombatTagService` |
| 7 | 复活保护 | 进场 3 秒免伤，可配「保护期也打不出伤害」 | `game/ProtectionService` |
| 8 | 奖励与反刷分 | 击杀 +5/+5/+1 金苹果、助杀窗口 8 秒 + 最低伤害 4、同人重复击杀 `0.5^n` 衰减（最低 10%） | `GameService.handleDeath`、`combat/AntiFarmService` |
| 9 | 等级 | 由累计经验纯函数换算（`base*growth^(n-1)`，上限 50），不另存等级 | `ProfileService.levelOf` |
| 10 | 赏金与连杀 | 连杀 5 起挂赏金（base 20 + 每杀 +10），击杀者全额领取；赏金只在内存，重启清零；连杀每 5 播报一次 | `game/BountyService`、`messages.yml` |
| 11 | 商店 | 14 件商品全配置驱动（普通物品/药水效果/外观解锁/箭袋扩容），仅大厅可开；**先下单、下场发放** | `shop/ShopService`、`listener/ShopListener` |
| 12 | 外观 | 6 类（击杀播报/死亡播报/击杀特效/聊天前缀/名字样式/称号），已购落库、界面装备、`/cosmetic` 管理 | `cosmetic/*`、`settings/PersonalGui` |
| 13 | 组队 | 邀请制、上限 8、互相免伤（含箭矢）、队长转交/踢人/解散；**只存内存** | `team/TeamService` |
| 14 | 地图与轮换 | 注册现有世界、`setspawn`、`scan`、ORDER/VOTE 轮换 + 倒计时播报、`/map next`、`/vote` | `map/MapService`、`RotationService`、`vote/VoteService` |
| 15 | 排行榜 | 聊天版 `/top`、GUI `/board`（左右键切日/周/月/年/总）、TextDisplay 全息榜；周期表单独存储并按结束时间清理 | `board/*`、`data/Period` |
| 16 | 界面层 | 侧边栏（15 行占位符）、Tab 头尾、头顶 `[Lv.n]名字[称号]` + 血量条 | `scoreboard/*`、`ui/TabService`、`display/DisplayService` |
| 17 | 假人 | 玩家皮肤僵尸，在线 < 3 自动上线；大师会追人、新手零伤害；可静音/复活/按玩家隐藏 | `bot/BotService` |
| 18 | 功能 NPC | 商店/外观/排行榜 NPC，皮肤、改名、移动、删除，`npcs.yml` 持久化 + 重启重生 | `npc/NpcService` |
| 19 | 加成 | 手动 / 每天定时 / 触发器（连杀 10、在线 8 人），coins/exp 分开、可限定玩家 | `boost/BoostService` |
| 20 | 网页控制台 | token 鉴权、5 步开服向导、约 60 项表单、YAML 编辑器、多文件、自动保存 + 校验、DB 只读排行、实时状态；`/link` 绑定码 → 玩家面板 | `web/WebConfigServer`、`resources/web/index.html` |
| 21 | 热更新 | `.hotfix`（zip）：rules 覆盖（`+N`/`-N`/`remove`）、actions（console/broadcast/title/sound）、可选新类名模块（独立 ClassLoader）、check/reload/export/unload | `hotfix/HotfixLoader` |
| 22 | 存储与备份 | SQLite/MySQL、Profile + 周期表、5 分钟异步存、`VACUUM INTO` 在线备份 zip、保留 N 份 | `data/*`、`backup/BackupService` |
| 23 | 跨服 | Bungee 插件消息 `/play`、大厅返回指定服务器（`proxy.mode`） | `proxy/ProxyService`、`game/LobbyService` |
| 24 | 管理命令 | 硬币/经验增减、`status`、`build` 建造模式、备份、代发绑定码、假人/NPC/boost/热更新 | `command/RootCommand` |

**明确没有（grep 0 命中或仅有间接实现）**：排队/匹配、观战、回放、赛季/Elo/段位、成就、任务、伤害数字、PlaceholderAPI、Discord/Webhook、bStats、玩家举报、练习场/决斗核心。

---

## 3. 与主流 brawl / practice / duel 服的差距

| 能力 | 主流做法（实例） | LiteBrawl | 判断 |
|---|---|---|---|
| 死亡后节奏 | 即时重生或 3 秒自动回场（Hypixel The Pit 即时重生；PvPManager 付费版有 Automatic Respawn） | 回大厅 + 手动点「开始」 | **真差距，优先补** |
| 连杀反馈 | 阶梯式播报 + 奖励 + 称号（KillStreaksRK 的 milestone announcements；The Pit 的 killstreak/megastreak） | 每 5 杀一句广播 + 赏金 | 有基础，缺「阶梯感」 |
| 战斗结算 | 赛后统计面板（StrikePractice：hits / longest combo / potion accuracy） | 只有一条死亡播报 | **真差距，成本低** |
| 观战 | 死亡后可观战（StrikePractice spectator、Phoenix Duels spectator） | 无 | 差距中等 |
| 段位/赛季 | Elo 天梯 + 赛季（StrikePractice Elo；Minemen Club「Modern Practice Season 1」） | 只有等级（经验换算） | 差距大，但受存储阻塞 |
| 对外数据 | PAPI 占位符 + 外部榜单 + 网页分析（ajLeaderboards、Plan） | 全部内置，不对外 | **差距明显，成本低** |
| 反作弊 | 外挂 Grim/Vulcan，不内置 | 无（也不该内置） | 应做「兼容」而非「自研」 |
| 地图/房间 | 多实例 + 队列（StrikePractice premium queue、Phoenix Duels queues） | 单图轮换 + 随机出生 | 与定位冲突，不建议 |

**LiteBrawl 反而更强、不要丢的东西**：零第三方依赖、点一下就能打（无排队等待）、网页后台 + 热更新 + 备份 + 假人这一套运营工具、单一 jar 覆盖「开图 → 开玩 → 运营」全流程。下面所有建议都以「不破坏这四条」为前提。

---

## 4. 建议清单

分组依据：**投入小见效快**＝单点改动、无新表、不改架构；**中等**＝新增一个子系统或新数据；**大改**＝改架构或多实例。

每条格式：功能 → 痛点 → 同类实例（链接 / 免费付费 / 维护 / 版本）→ 落点 → 前置与风险 → 优先级依据。

### 4.1 投入小见效快

#### S1. 连杀阶梯 + 多杀 + 首杀播报

- **是什么**：把「每 5 杀一句广播」升级为阶梯：首杀（First Blood）、3/5/10/15/20 杀各有独立文案与音效，5 秒内连杀 2/3/4 人出「双杀/三杀/四杀」，高阶段用 Title 而不是聊天。
- **痛点**：现在的正反馈是「一句话 + 赏金数字」，玩家感受不到「我正在变强」；而这是 FFA 里最便宜的情绪价值。
- **同类实例**：
  - KillStreaksRK — <https://www.spigotmc.org/resources/137191> — 价格页面未标注（**未核实**免费/付费），测试 1.20 / 1.20.6 / 1.21 / 26.1，2026-09 仍在更新；功能含里程碑播报、赛季、Discord webhook、防刷连杀。
  - KillStreaks（PhyzerK）— <https://www.spigotmc.org/resources/4695> — 聚合站标注**免费/开源**（CC BY-NC-SA），但只测到 1.12、已停更；说明「小插件做这件事很成熟，但没人跟到 1.21」（原资源页未逐一打开，**未核实**）。
  - Hypixel The Pit（线上 FFA）— <https://pit.wiki/Gold> 提到 killstreak 可作为购买项、赏金随连杀增长；可作玩法参照。
- **落点**：`messages.yml` 新增 `streak.tiers`；`MessageService` 读阶梯；`GameService.handleDeath` 已有 streak 分支（可直接扩展）；`CombatService` 加 5 秒多杀窗口；`Msg`/Adventure 出 Title 与 Sound。
- **前置/风险**：无 D1/D2 依赖，纯内存。风险只有一个：播报过量刷屏 → 默认只对 ≥5 杀广播，低阶梯只给自己看。
- **优先级依据**：留存（即时反馈）+ 工程量（1 个文件 + 1 段逻辑），**最高性价比**。

#### S2. 战斗日志惩罚（战斗中退出 = 记一次死亡）

- **是什么**：玩家在战斗标记内退出，判一次死亡：`deaths+1`、连杀清零、赏金按「被击杀」处理（可配是否给击杀者奖励），并在全服播报「XX 逃离了战斗」。
- **痛点**：当前 `PlayerListener.onQuit → GameService.quit` 只做 `playing.remove / quivers.clear / combat.clear`，**不记死亡、不清连杀、不动赏金**——打到一半退出就是零成本逃跑。这是公平性漏洞，不是新玩法。
- **同类实例**：
  - PvPManager Lite — <https://www.spigotmc.org/resources/845> — **免费**（付费版 <https://www.spigotmc.org/resources/10610>），测试 1.8–26.3，2026-10 更新；核心卖点就是「Prevent Combat Log with various punishments」+ 标记期禁珍珠/禁命令。
- **落点**：`listener/PlayerListener.onQuit` → 先查 `combatTag.inCombat(player)`，再走 `GameService` 的死亡结算子集；`BountyService.claim` 复用。
- **前置/风险**：**受 D2 影响**——若要给击杀者发硬币，需要 `profiles().get()` 命中缓存，未命中会主线程 JDBC。建议第一版只做「记死亡 + 清连杀 + 播报」，不发钱，完全避开 D2。误伤掉线：只在「标记剩余 > 0」时判定，且给 10 秒重连宽限（推测：需要额外状态位）。
- **优先级依据**：公平性（影响所有对局可信度）+ 工程量小；不做的话，后面任何「战绩/赛季」都会被刷退污染。

#### S3. 末影珍珠冷却（可配置）+ 标记期禁用

- **是什么**：`combat.pearl-cooldown-seconds`（默认沿用原版手感），冷却中右键提示剩余秒数；可选「战斗标记期间不能使用珍珠」。
- **痛点**：珍珠是商店 15 硬币的商品、也是 brawl 里最强的位移；当前**没有任何珍珠相关配置**（grep 只命中商店条目），等于把节奏交给原版默认值，服主无法调。
- **同类实例**：
  - StrikePractice — <https://www.spigotmc.org/resources/46906> — **付费 €18.99**（价格见 Phoenix 对比页），测试 1.8–1.21，2026 仍在更新；内置 enderpearl cooldown，并把它接到 placeholder / scoreboard / XP bar。
  - PvPManager（Lite/付费）— 标记期可禁用珍珠，同上链接。
- **落点**：`listener/CombatListener`（右键/传送事件）+ `Settings` + `config.yml` 的 `combat` 段 + 侧边栏占位符（可选）。
- **前置/风险**：无。风险：与「商店卖珍珠」的经济耦合——冷却太长会让 15 硬币的道具变废，默认值要保守。
- **优先级依据**：体验/平衡，工程量极小；属于「配置面缺失」而不是新系统。

#### S4. 死亡后自动再进场（可配置，默认关）

- **是什么**：死亡 → N 秒后自动 `start()`（随机新出生点 + 保护），不再强制回大厅；保留「回大厅」按钮给想买东西的人。
- **痛点**：现在「死亡 → 回大厅 → 点开始」三步，把 FFA 的连续感打断了；新手尤其容易在这一步流失。
- **同类实例**：
  - PvPManager 付费版 — <https://www.spigotmc.org/resources/10610> — **付费**，1.8–26.3，2026-10 更新；「Automatic Respawn」明确列为 premium 功能。
  - Hypixel The Pit — <https://hypixel.fandom.com/wiki/The_Pit> — 线上 FFA，死亡即刻重生（玩法参照）。
- **落点**：`GameService.onRespawn`（已有 `runTask → prepareLobby`）、`PlayerListener.onRespawn`、`config.yml` 新增 `respawn.auto` / `delay-seconds`。
- **前置/风险**：**与 D1 直接相关**——自动进场会调用 `givePendingPurchases`，D1 未修时「重启丢单」会更频繁地被触发。建议与 D1 同批做。风险：跳过大厅会削弱商店/外观的曝光（这是设计取舍，默认关闭最稳）。
- **优先级依据**：留存（缩短再战间隔）+ 工程量（一个开关）；但**必须先接受 D1 的前置**。

#### S5. PlaceholderAPI 扩展 + 只读数据快照

- **是什么**：发布一组占位符（`%litebrawl_kills%`、`%litebrawl_deaths%`、`%litebrawl_kd%`、`%litebrawl_level%`、`%litebrawl_coins%`、`%litebrawl_streak%`、`%litebrawl_bounty%`、`%litebrawl_board_<榜单>_<名次>%`），供 TAB、菜单、全息、其它榜单插件直接读。
- **痛点**：LiteBrawl 把所有展示都内置了（侧边栏/Tab/全息），服主想接自己的 TAB 或菜单就只能改代码；而生态里几乎所有展示型插件都靠 PAPI。
- **同类实例**：
  - PlaceholderAPI — <https://www.spigotmc.org/resources/6245> — **免费**，1.8–1.21，长期维护（生态事实标准）。
  - ajLeaderboards — <https://www.spigotmc.org/resources/85548>（源码 <https://github.com/ajgeiss0702/ajLeaderboards>，GPL-3.0）— **免费**，1.8–26.1，2026-04 更新；它把任意 PAPI 数值变成榜单，LiteBrawl 一旦提供占位符就能被它直接消费。
  - PvPManager / StrikePractice 都提供 PAPI 变量（上面链接）。
- **落点**：新增 `integration/LiteBrawlExpansion`；数据源改为 `ProfileService` 的**内存快照**（不是 `get()`）。
- **前置/风险**：**硬受 D2 阻塞**——如果占位符实现走 `profiles().get(player)` 且缓存未命中，就等于把 JDBC 塞进每 tick 的渲染路径。必须先有「只读快照 + 未命中返回占位」。
- **优先级依据**：降低管理员工作量（不用再手搓展示）+ 生态放大；工程量小但**依赖 D2**。

#### S6. 伤害数字 + 受击反馈

- **是什么**：命中时在目标头顶飘 `-4.5` 的短命 TextDisplay（只对本人可见或全可见可配），暴击换色；受击音效与低血量提示。
- **痛点**：现在只有血条，没有「这一下打得多重」的即时感；对练枪/练连招的玩家，反馈密度直接决定手感。
- **同类实例**：
  - Damage Indicator（PunJarrr）— <https://www.spigotmc.org/resources/135211> — **免费**，1.19.4–26.3，2026-11 更新；默认屏蔽 PLAYER，可配置打开（做 PvP 需要打开）。
  - Damage Indicators（Lightre）— <https://www.spigotmc.org/resources/129157> — **免费**（ARR 许可），1.21–1.21.8，2026 更新。
- **落点**：`listener/CombatListener`（`EntityDamageByEntityEvent`）+ 复用 `BoardService` 里已用过的 TextDisplay 经验；限流：每次伤害 1 个实体、1 秒内合并。
- **前置/风险**：无。风险：高频实体带来的 GC/网络压力 → 必须做「同一目标 0.3 秒内合并」，并给开关。
- **优先级依据**：手感/留存，工程量小；但属于「锦上添花」，排在 S1–S4 之后。

---

### 4.2 中等

#### M1. 观战模式（死亡后观战）

- **是什么**：死亡后进 spectator，视角锁定击杀者或自由飞行，给一个「退出观战 / 回到大厅」物品；可配置「只能观战 30 秒」。
- **痛点**：现在死亡即被传送回大厅，玩家看不到「谁杀了我、他怎么打的」，也学不到东西；对内容创作者更是不友好。
- **同类实例**：
  - StrikePractice — <https://www.spigotmc.org/resources/46906> — **付费 €18.99**，1.8–1.21，2026 更新；明确的 Spectator mode。
  - Phoenix Duels — <https://www.phoenixplugins.com/> — **付费 €19.99 / 有免费 Lite**，1.20.4–26.3，2026-11 更新；含 spectator mode。
- **落点**：新增 `game/SpectateService`；`GameService.handleDeath` 后延迟切模式；`PlayerListener.onQuit` 必须清理（**参考 D6 的教训**：退出不清理状态会残留）。
- **前置/风险**：无 D1/D2；风险在「状态清理」——观战者不能被计入 `%alive%`、不能被假人锁定、不能触发即死方块（`LethalBlockService` 已判 SPECTATOR，需确认）。
- **优先级依据**：留存（学习与社交）+ 内容传播；工程量中等（一个新服务 + 事件清理）。

#### M2. 战斗结算面板（本局统计）

- **是什么**：死亡后给自己（或击杀双方）一个结算：造成伤害、命中数、最高连击、命中率、拿到/失去的赏金、本局存活时长。
- **痛点**：现在只有「谁杀了谁」，玩家不知道「我这一局打得怎么样」；而对 brawl 来说，可量化的进步感就是留存。
- **同类实例**：
  - StrikePractice — 赛后 inventory view + fight statistics（hits / longest combo / potions thrown / accuracy），链接同上，**付费**。
- **落点**：`combat/CombatService` 已有「伤害归属」记录，扩成「按玩家累计」；`GameService.handleDeath` 组装消息/箱子界面；`Profile` 不落库（本局内存即可）。
- **前置/风险**：无。风险：统计口径（伤害是否含护甲吸收、是否算假人）要先定死，否则玩家会质疑数字。
- **优先级依据**：留存（进步感）+ 工程量（复用现有伤害归属）；比观战更便宜。

#### M3. 赛季 + 赛季榜 + 段位

- **是什么**：每 N 周一季，赛季内独立统计（击杀/胜场/K-D/最高连杀），赛季结束发一次奖励并重置赛季表；段位可用「K-D 或积分分档」而不是真 Elo（FFA 没有公平对位，Elo 意义有限——**推测**）。
- **痛点**：现在只有「总榜」与「日/周/月/年榜」，缺少「这一季我还能追上」的目标感；周期榜是滚动窗口，不是赛季叙事。
- **同类实例**：
  - Minemen Club — <https://minemen.club> — 线上服，服务器列表页显示「MODERN PRACTICE SEASON 1 OUT NOW」，说明赛季是练习/竞技服的常规运营手段（版本 1.7.10–1.8.9 / 1.21.4+）。
  - StrikePractice — Elo ranks（**付费**，链接同上）。
  - Plan — <https://modrinth.com/plugin/plan>（LGPL-3.0，**免费**，1.12.2–26.3，2026-11 更新）可作为「网页侧赛季/周期统计」的参照实现。
- **落点**：`data/Period` 扩一个 `SEASON` 维度或新表；`Storage/SqlStorage` 新查询；`BoardService` 新榜单类型；`GameService` 结算时写赛季表。
- **前置/风险**：**受 D2 阻塞**（新增周期表读写会放大「主线程 JDBC + 单连接」问题）；**受 D1 阻塞**（赛季奖励若发物品/硬币，必须有可靠落库）。风险：赛季重置涉及删数据，必须先有备份（`BackupService` 已有，可复用）+ 演练。
- **优先级依据**：留存（长线目标）最高，但工程量与数据风险也最高；建议放在 D1/D2 修完之后。

#### M4. 成就系统

- **是什么**：一次性里程碑（首杀、10 连杀、1000 杀、单局 5 杀不死、被悬赏后反杀…），完成即播报 + 给硬币/外观，长期展示在 `/stats` 或网页。
- **痛点**：等级只有「经验曲线」，没有「具体做了什么」；成就提供的是「可讲述的目标」，比等级更能驱动探索。
- **同类实例**：
  - Advanced Achievements — <https://www.spigotmc.org/resources/119689>（源码 <https://github.com/LucidAPs/AdvancedAchievements>，GPL-3.0）— **免费**，1.18–26.3，2026-11 更新；55 类成就、奖励、排行榜。
  - Hypixel The Pit — 分层成就（如「The Streak: 连杀 10」），<https://hypixel.fandom.com/wiki/The_Pit>。
- **落点**：新 `achievement/AchievementService` + `Profile` 新列（或 `settings` 里的位图）+ GUI 页；播报复用 `messages.yml`。
- **前置/风险**：**受 D1 阻塞**（成就必须落库，否则重启全没）；**受 D2 阻塞**（批量写）。风险：成就定义一旦发布就不能随便改 id，否则玩家进度错乱。
- **优先级依据**：留存（长期目标）+ 内容量；工程量中等偏大（要设计 30–50 条成就）。

#### M5. 单场事件模式（KOTH / 最后一人 / Juggernaut）

- **是什么**：管理员或定时触发一场 5–10 分钟的事件：占点（KOTH）、最后存活（LMS）、一人对全场（Juggernaut），事件期间独立计分与播报，结束发奖励后回到普通 FFA。
- **痛点**：单图 FFA 玩久了会平；事件是「不用加新地图、不用加新模式」就能制造峰值在线的手段。
- **同类实例**：
  - StrikePractice — 自动事件：1v1 锦标赛、Sumo、Last Man Standing、KOTH、Juggernaut，并带 staff/VIP 的 GUI，链接同上，**付费**。
- **落点**：`map/RotationService`（调度）+ 新 `event/EventService` + `ScoreboardService` 顶部状态行 + Title/音效。
- **前置/风险**：无 DB 依赖；但需要「事件区域」的概念（KOTH 点/缩圈中心），要么用地图里的方块标记（复用 `/map scan` 的思路），要么新增 `/map eventpoint`。**推测**：这是中档里唯一会明显增加地图配置复杂度的一项。
- **优先级依据**：留存峰值（活动驱动）+ 工程量中等；建议先做 KOTH 一种，验证后再扩。

---

### 4.3 大改

#### L1. 排队 / 匹配 + 多实例

- **是什么**：从「一张图一个世界」升级为「多个场次并存 + 玩家排队入场」，可以做 1v1 决斗、2v2、或者「满员才开」的场次。
- **同类实例**：
  - StrikePractice — premium queue（限流/排位队列），**付费 €18.99**，1.8–1.21。
  - Phoenix Duels — queues + matchmaking，**付费 €19.99 / 免费 Lite**，1.20.4–26.3。
  - Minemen Club — 每个战斗类型独立队列与榜单（线上）。
- **落点**：`MapService`/`RotationService` 重写为「实例调度」；`GameService` 从「单集合 playing」变成「多局状态」；`Scoreboard`/`Tab` 需要按局渲染。
- **前置/风险**：**D2（并发读写放大）+ D3（世界规则全局生效，多世界会互相破坏）+ 架构重写**。这不是加功能，是换产品形态。
- **优先级依据**：与「点一下就能打、单服零依赖」的定位正面冲突；除非明确要做竞技网络，否则不做。

#### L2. 回放系统

- **是什么**：录制玩家动作/弹道/方块变化，支持回放、暂停、变速、切视角，用于申诉与内容创作。
- **同类实例**：
  - AdvancedReplay — <https://www.spigotmc.org/resources/52849>（源码 <https://github.com/Jumper251/AdvancedReplay>，GPL-3.0；Modrinth <https://modrinth.com/plugin/advancedreplay>）— **免费**，1.8–1.21，2025-12 更新；**必须装 ProtocolLib**。
  - StrikePractice — replay your fights，**付费**。
- **落点**：协议层录制 + 存储 + 清理策略；与现有 `hotfix`/`backup` 无耦合。
- **前置/风险**：引入 ProtocolLib 直接违背「不依赖任何第三方插件」；录制开销与磁盘增长需要独立治理。
- **优先级依据**：维护成本高、与轻量定位冲突；**不建议自研**。

---

## 5. 不建议做的功能

| # | 不建议 | 理由 |
|---|---|---|
| N1 | 整套 Practice / Duel 核心（arena 重置、kit 编辑器、30+ 模式） | 与「随机出生点大乱斗、人人同一套铁装」的定位冲突；StrikePractice / Phoenix Duels 已把这套做到极致（前者 €18.99、后者 €19.99），自研等于重做一个产品，且 LiteBrawl 的差异化恰恰是「不用排队」。 |
| N2 | 回放（自研或内置） | AdvancedReplay 免费但**依赖 ProtocolLib**；轻量零依赖是本项目卖点。若真需要，外挂即可，不要内置。 |
| N3 | Battle Pass / 赛季通行证 / RPG 技能树 | 与「固定装备、公平」冲突；RevampBattlePass（<https://www.spigotmc.org/resources/117343>，**免费**，1.8–26.2，2026 更新）这类插件本身就说明它是重型系统：要赛季表、双轨奖励、每日任务、编辑器。LiteBrawl 的等级是纯函数换算，加通行证等于重做数据模型。 |
| N4 | 抽奖箱 / 宝箱（crate/gacha） | 赌博争议 + 破坏硬币经济的可预期性；UltraCosmetics 的 treasure chest（<https://www.spigotmc.org/resources/10905>，**免费** AGPL，1.8.8–26.3）是这类做法的代表，适合大服，不适合「14 件明码标价商品」的 LiteBrawl。 |
| N5 | 自研反作弊 | Grim（<https://github.com/GrimAnticheat/Grim>，**免费** GPL-3.0，1.8–26.3，2026-12 仍在提交）是 5 年、5000+ commit 的项目；自研不现实。正确做法是「保证战斗改动不误判 + 文档推荐 Grim」。 |
| N6 | 自建独立排行榜网站 / 跨服全功能大厅 | 已有网页后台 + 全息榜 + `/play`；边际收益低。要做「对外数据」用 S5（PAPI）+ Plan 这类现成方案即可。 |
| N7 | 交易 / 拍卖 / 持久物品经济 | FFA 单局没有持久物品，硬币只服务于外观与消耗品；加交易会引入 RMT、刷币与「装备差距」，直接毁掉「人人同装」。 |

---

## 6. 优先级总表

评分口径：留存＝对「明天还来」的影响；管理＝对服主日常操作量的影响；工程量＝相对本仓库现有结构；缺陷依赖＝是否被 D1/D2/D3 卡住。

| 建议 | 留存 | 管理 | 工程量 | 缺陷依赖 | 综合 |
|---|---|---|---|---|---|
| S1 连杀阶梯/多杀/首杀 | 高 | 低 | 很小 | 无 | **P0** |
| S2 战斗日志惩罚 | 中（公平） | 低 | 小 | 部分 D2（可规避） | **P0** |
| S3 珍珠冷却 | 中 | 低 | 很小 | 无 | **P0** |
| S4 自动再进场 | 高 | 低 | 小 | D1（前置） | **P1** |
| S5 PAPI 扩展 | 中 | 高 | 小 | **D2（硬阻塞）** | **P1** |
| S6 伤害数字 | 中 | 低 | 小 | 无 | P1 |
| M2 战斗结算 | 中 | 低 | 中 | 无 | P1 |
| M1 观战 | 中 | 低 | 中 | 无 | P2 |
| M5 事件模式 | 高（峰值） | 中 | 中 | 无 | P2 |
| M3 赛季/段位 | 高 | 中 | 大 | **D1+D2** | P3 |
| M4 成就 | 中 | 低 | 中偏大 | **D1+D2** | P3 |
| L1 排队/多实例 | 未知 | 高 | 很大 | D2+D3 | 不做 |
| L2 回放 | 中 | 中 | 大 | 引入 ProtocolLib | 不做 |

**落地顺序建议**：D1 → S1/S2/S3（同一批，都是 `GameService` + `CombatListener` 周边）→ D2 → S5/S4 → M2 → M1/M5 → 视数据再谈 M3/M4。

---

## 7. 未核实与推测清单

为避免把判断当事实，单独列出：

- **未核实**：KillStreaksRK 的价格（页面未标价）；KillStreaks（PhyzerK）的免费/开源状态（取自聚合站，原资源页未打开）；Phoenix Duels 的「免费 Lite」具体限制（仅从官方对比页读到「最多 5 kits / 22 of 48 rules」）。
- **推测**：
  - 「FFA 用 Elo 意义有限、更适合 K-D 分档」——我的判断，非任何插件文档结论。
  - 「事件模式需要额外的地图事件点配置，会让开图流程变复杂」——基于现有 `/map scan` 只读方块、无区域概念的代码结构推断。
  - 「自动再进场会削弱商店/外观曝光」——设计取舍推断，需用数据验证。
- **版本/价格时效**：所有「1.8–26.3」「€18.99」等都取自 2026-12-06 的页面，后续可能变化。

---

## 8. 参考链接

插件 / 项目：

- StrikePractice — <https://www.spigotmc.org/resources/46906>
- Phoenix Duels — <https://www.phoenixplugins.com/>
- PvPManager Lite — <https://www.spigotmc.org/resources/845>；付费版 — <https://www.spigotmc.org/resources/10610>
- AdvancedReplay — <https://www.spigotmc.org/resources/52849>；<https://modrinth.com/plugin/advancedreplay>
- Grim Anticheat — <https://github.com/GrimAnticheat/Grim>
- Plan — <https://modrinth.com/plugin/plan>
- ajLeaderboards — <https://www.spigotmc.org/resources/85548>；<https://github.com/ajgeiss0702/ajLeaderboards>
- PlaceholderAPI — <https://www.spigotmc.org/resources/6245>
- UltraCosmetics — <https://www.spigotmc.org/resources/10905>
- Advanced Achievements — <https://www.spigotmc.org/resources/119689>
- Quests — <https://www.spigotmc.org/resources/23696>；<https://github.com/LMBishop/Quests>
- RevampBattlePass — <https://www.spigotmc.org/resources/117343>
- KillStreaksRK — <https://www.spigotmc.org/resources/137191>
- Damage Indicator — <https://www.spigotmc.org/resources/135211>；Damage Indicators — <https://www.spigotmc.org/resources/129157>
- DiscordSRV — <https://www.spigotmc.org/resources/18494>；<https://github.com/DiscordSRV/DiscordSRV>

服务器 / 玩法参照：

- Hypixel The Pit Wiki（赏金/连杀/成就）— <https://pit.wiki/Gold>
- Hypixel Wiki The Pit — <https://hypixel.fandom.com/wiki/The_Pit>
- Minemen Club — <https://minemen.club>

仓库内相关：

- `AUDIT-REPORT.md` D1（pending/bonus 只存内存）、D2（主线程 JDBC + 单连接）、D3（世界规则全局生效）
- `README.md`、`src/main/resources/config.yml`（功能面最全的两份文档）
