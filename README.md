# LiteBrawl

<img src="assets/icon.png" alt="LiteBrawl" width="160" align="right" />

[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/DengzaDev/LiteBrawl?label=release)](https://github.com/DengzaDev/LiteBrawl/releases)
[![Paper](https://img.shields.io/badge/Paper-1.21.1-blue.svg)](https://papermc.io)
[![Java](https://img.shields.io/badge/Java-21-orange.svg)](https://adoptium.net)

> [English](README.en.md) · 中文

小型「随机出生点大乱斗」插件，为 **Paper 1.21.1 / Java 21** 编写。

玩家点一下就开始，随机丢到地图里一颗绿宝石块上，人人同一套铁装、4 支会自动补充的箭，
踩到竹马赛克直接死。击杀攒硬币和经验，连杀会被挂赏金，攒够了去商店买药水和外观，
地图到点自动轮换。自带侧边栏、Tab、全息排行榜、陪练假人、功能 NPC，
以及一个跑在 8787 端口的本地网页控制台——改配置、看数据、玩家查战绩都不用进游戏。

> 单服设计，不依赖任何第三方插件。SQLite 开箱即用，也支持 MySQL。

## 目录

- [特性](#特性)
- [快速开始](#快速开始)
- [玩法规则](#玩法规则)
- [命令](#命令)
- [配置速查](#配置速查)
- [侧边栏与 Tab](#侧边栏与-tab)
- [网页控制台](#网页控制台)
- [热更新](#热更新)
- [加成与反刷分](#加成与反刷分)
- [数据存储](#数据存储)
- [跨服](#跨服)
- [已知限制](#已知限制)
- [开发与验证脚本](#开发与验证脚本)
- [许可证](#许可证)

## 特性

**玩法**

- 随机出生点：读地图里**已存在**的绿宝石块作为出生点，插件不放置任何方块
- 固定装备：铁剑 + 力量 I 的弓 + 4 箭 + 64 牛排 + 三件铁甲，全部不可损坏
- 箭袋：射出后 5 秒补回一支，上限 4 支；满袋时禁止拾取，落地 3 秒清除
- 即死方块：踩到竹马赛克（含台阶/楼梯变体）立刻死亡，站桩不动也会判定
- 全套保护：禁破坏、禁放置、禁流动、岩浆免伤、除玩家外不刷怪
- 攻击无冷却（1.8 连点手感）、击退倍率可调、战斗标记期间禁止回大厅

**经济与排行**

- 击杀 +5 硬币 +5 经验 +1 金苹果，助杀 +2/+2，死亡不扣钱
- 等级由累计经验纯函数换算，不另外存一份，避免数值漂移
- 连杀悬赏：连杀 5 次开始被挂赏金，被别人拿下时全额转给击杀者
- 反刷分：反复杀同一个人收益按 `0.5^n` 递减，最低 10%
- 全息排行榜（TextDisplay）左右键切换日/周/月/年/总榜，也可 `/board` 开面板

**社交与外观**

- 组队：邀请制、上限 8 人、队友互相免伤（含箭矢），队长退出自动转交
- 10 类外观、46 种粒子特效、68 件商店商品：播报 / 击杀、命中、阵亡、进场 / 箭矢轨迹 / 聊天前缀 / 名字样式 / 称号
- 头顶铭牌 `[Lv.n]名字[称号]` + 血量条，Tab 同步显示

**运营工具**

- 多地图轮换：ORDER 按顺序、VOTE 票选，换图全员回大厅
- 切图保护：最后 15 秒禁止进入旧局，点击开始会预约下一张地图并自动入场
- 陪练假人：人数不够自动上线，大师近战追人、骷髅弓箭手远程射击、新手打不出伤害，可静音
- 功能 NPC：商店 / 外观 / 排行榜，右键打开对应界面，重启自动重生
- 双倍加成：手动开、每天定时开、或由连杀/在线人数触发
- 热更新：不重启就能改配置、执行动作、加载新类名的模块
- 扩展系统：把带清单的 JAR 放进 `extensions/`，即可注册监听器、命令、配置与任务
- 每次 GitHub Release 自动附带一个可直接编辑的 `.hotfix` 热更新模板包

**网页控制台**

- 管理端：开服向导、约 60 项表单、带高亮的 YAML 编辑器、多文件编辑、自动保存、
  数据库只读浏览、实时仪表盘
- 玩家端：游戏里 `/link` 拿绑定码，网页上查自己的战绩、换外观

## 快速开始

### 环境要求

| 项 | 要求 |
|---|---|
| 服务端 | Paper 1.21.1 |
| Java | 21 |
| 编译 | JDK 21 + Maven |
| 数据库 | SQLite（内置，默认）或 MySQL（可选） |

### 下载

不想自己编译的话，直接从 [Releases](https://github.com/DengzaDev/LiteBrawl/releases/latest)
下载 `LiteBrawl-x.y.z-Release.jar`，丢进服务器的 `plugins/` 目录即可。

### 编译

需要 **JDK 21** 和 Maven：

```bash
git clone https://github.com/DengzaDev/LiteBrawl.git
cd LiteBrawl
mvn -B package
```

产物：`target/LiteBrawl-1.1.9-Release.jar`。
SQLite 与 MySQL 驱动已经 shade 进包里，服务器上不需要额外装依赖。

### 部署

1. 把 jar 放进服务器的 `plugins/` 目录
2. 重启服务器，生成 `plugins/LiteBrawl/config.yml`
3. 改完配置执行 `/litebrawl reload`（切换存储类型需要重启）

首次启动会自动生成 `web.token` 并把控制台地址打印出来。

### 三步开图

地图必须是服务器目录里**真实存在的世界文件夹**，插件不会凭空生成。

```
/maps create arena1 第一竞技场      # 目录名 arena1，显示名「第一竞技场」
/map setspawn                       # 站到出生点，把脚下设为出生点
/map scan                           # 扫描地图里已有的绿宝石块作为出生点
```

`/map scan` 只读不写。扫描中心是出生点，范围 `spawn.scan-radius`（默认 160 格），
高度默认覆盖 -64 ~ 320，天空图和洞穴图也能扫到。地图大时临时加大半径：

```
/map scan 400
```

结果缓存在 `maps.yml`。之后玩家进服会拿到大厅物品，右键下界之星（8 号槽）即可进战场。

## 玩法规则

| 规则 | 实现 |
|---|---|
| 右键快捷栏物品开始 | 进服自动发放「开始游戏」，右键或 `/start` |
| 公共战场出生 | 从缓存中抽样，优先远离对手、假人和最近死亡点，入场前复核方块与净空 |
| 固定装备 | `kit` 段配置，进战场自动穿戴 |
| 装备不掉耐久 | `setUnbreakable(true)` + 隐藏标记 |
| 箭 5 秒补 1、上限 4 | 箭是真实物品，射出后按玩家计时补回；满袋禁止拾取 |
| 踩竹马赛克即死 | 每 0.25 秒轮询脚下与脚部方块，对假人也生效；创造模式会被切回生存再判定 |
| 禁破坏 / 放置 | 取消 `BlockBreakEvent` / `BlockPlaceEvent`，`litebrawl.bypass.build` 可绕过 |
| 岩浆不掉血 | `LAVA / FIRE / FIRE_TICK / HOT_FLOOR` 免伤 |
| 不刷怪 | 取消所有非玩家 `LivingEntity` 生成（盔甲架与 TextDisplay 豁免），启动时清理存档里的旧怪 |
| 液体不流动 | 取消 `BlockFromToEvent`，火焰蔓延与点燃一并取消 |
| 击杀奖励 | 死亡结算时给击杀者 `rewards.kill` |
| 助杀判定 | `assist-window-seconds` 内造成 ≥ `assist-min-damage` 伤害且不是击杀者 |
| 死亡不扣硬币 | 死亡只累加 `deaths` |
| 死亡回出生点 | 重设重生点并清空状态，需要重新点「开始」 |

## 命令

### 玩家

| 命令 | 别名 | 说明 |
|---|---|---|
| `/start` | | 进入战场 |
| `/shop` | | 打开商店（只能在大厅用） |
| `/stats [玩家]` | | 查看累计战绩 |
| `/battle` | | 查看公共战场本局战报 |
| `/battle history`、`/battle last`、`/battle 1` 至 `/battle 5` | | 列出个人记录、查看最近一局或指定记录 |
| `/duel <玩家>`、`/duel casual <玩家>` | | 发起排位或休闲约战 |
| `/duel queue [ranked\|casual]`、`/duel leavequeue` | | 加入匹配（默认排位）或离队 |
| `/duel accept`、`/duel deny`、`/duel cancel` | | 接受、拒绝或撤销邀请 |
| `/duel rematch` | `/rematch` | 沿用上局模式，邀请最近的对手再战 |
| `/duel info`、`/duel spectate` | | 查看精力、段位、排队状态或选择观战 |
| `/top <kills\|level\|coins\|deaths>` | `/leaderboard`、`/lbboard` | 聊天版排行榜 |
| `/board` | `/boards`、`/rank` | 排行榜面板，左右键切换时间维度 |
| `/sb` | | 开关侧边栏记分板 |
| `/team [create\|accept\|leave\|invite <玩家>]` | | 不带参数打开组队界面 |
| `/cosmetic [list\|equip <id>\|off <类型>]` | `/cos` | 管理已购买的外观 |
| `/spawn` | | 返回出生点（战斗中不可用） |
| `/vote [地图id]` | `/mapvote` | 给下一张地图投票 |
| `/play [服务器名]` | `/hub` | 通过代理跳服（需配置 `proxy`） |
| `/link` | `/bind` | 生成网页面板绑定码 |
| `/weaponname <sword\|bow> <名称>` | `/wname`、`/renameweapon` | 购买并修改自己的剑/弓名称，支持 `&` 颜色 |

### 管理员

需要 `litebrawl.admin`（默认 op）。`/litebrawl` 可以简写为 `/lb`。

| 命令 | 说明 |
|---|---|
| `/maps create <目录名> <显示名>` | 把服务器里的世界注册为地图 |
| `/maps list` / `/maps select <id>` | 列出 / 切换当前地图 |
| `/maps check` | 查看地图能否参与轮换及原因 |
| `/maps delete <id>` | 删除地图注册（**不删世界文件**） |
| `/map setspawn` | 把脚下设为当前地图出生点 |
| `/map scan [半径]` | 重新扫描出生方块 |
| `/map info` | 当前地图信息 |
| `/map bar set\|remove\|list <榜单>` | 全息排行榜 |
| `/map next` | 立刻切到下一张地图 |
| `/litebrawl reload` | 重载配置 |
| `/litebrawl coins give\|take\|set <玩家> <数量>` | 调整硬币 |
| `/litebrawl exp give\|take\|set <玩家> <数量>` | 调整经验 |
| `/litebrawl status` | 一次性看清服务端状态（排查用） |
| `/litebrawl link <玩家名>` | 替玩家代发网页绑定码（离线也行） |
| `/litebrawl backup now\|list` | 完整备份（配置 + 数据库）/ 查看已有备份 |
| `/lb bot spawn [数量]` / `/lb bot archer [数量]` | 随机生成陪练假人 / 生成骷髅弓箭手 |
| `/lb bot clear` / `/lb bot count` | 清空假人 / 查看当前数量 |
| `/lb npc set <shop\|cosmetic\|board>` | 在脚下创建功能 NPC |
| `/lb npc move` / `remove` / `name <名字>` / `skin <玩家>` / `list` | 操作最近的 NPC |
| `/lb kit save <id> [名称]` | 把当前快捷栏中的剑/弓/箭/食物位置保存成装备预设 |
| `/lb kit list` / `remove <id>` | 查看 / 删除服务器装备预设 |
| `/lb boost start <coins\|exp\|both> <秒> [倍率] [玩家,...]` | 开启加成 |
| `/lb boost stop <coins\|exp\|both>` / `info` | 关闭 / 查看加成 |
| `/lb boost schedule add\|list\|remove` | 每天定时的加成 |
| `/lb hotfix ...` | 热更新，见[下文](#热更新) |

## 配置速查

配置分三个文件，改完都能用 `/litebrawl reload` 生效：

| 文件 | 内容 |
|---|---|
| `config.yml` | 全部玩法与系统参数，每一段都有中文注释 |
| `messages.yml` | 击杀 / 死亡 / 连杀播报文案与武器名 |
| `maps.yml`、`boards.yml`、`npcs.yml`、`boost.yml` | 由命令生成的数据文件 |

插件启动和 `/litebrawl reload` 时会自动把新版发行包中的新增键合并进现有
`config.yml`、`messages.yml`：只补缺失项，不覆盖已修改的值，原有注释会保留；
发生变更前会生成同名 `.bak` 备份。

### 初始装备 `kit`

默认不戴头盔，铁甲 + 可自定义战刃 + 力量 I 的弓 + 4 箭 + 64 熟牛排，全部不可损坏。

```yaml
kit:
  helmet: NONE
  sword: IRON_SWORD
  sword-name: "<red><bold>LiteBrawl 战刃</bold></red>"
  sword-lore:
    - "<gray>人人相同的基础武器</gray>"
  sword-enchants: {}
  sword-custom-model-data: 0
  sword-glow: false
  bow-name: "<aqua><bold>LiteBrawl 长弓</bold></aqua>"
  bow-lore:
    - "<gray>稳定、轻巧的远程武器</gray>"
  bow-custom-model-data: 0
  bow-glow: false
  arrows: 4
  arrow-regen-seconds: 5   # 每 5 秒补一支
  max-arrow-bonus: 2       # 商店箭袋扩容最多加到 4+2=6
  unbreakable: true
```

`kit-layouts` 提供 `default` / `archer` / `melee` 三种物品栏排列，玩家在个人设置界面里切换。

### 出生点与即死方块 `spawn`

```yaml
spawn:
  block: EMERALD_BLOCK     # 出生方块
  lethal-blocks: [BAMBOO_MOSAIC, BAMBOO_MOSAIC_SLAB, BAMBOO_MOSAIC_STAIRS]
  lethal-affects-bots: true
  y-offset: 2
  scan-radius: 160
  scan-y-min: -64
  scan-y-max: 320
```

写基础方块名时，它的台阶 / 楼梯变体会自动一起生效。

### 奖励与悬赏 `rewards` / `bounty`

```yaml
rewards:
  kill:   { coins: 5, exp: 5, golden-apples: 1 }
  assist: { coins: 2, exp: 2 }
  assist-window-seconds: 8
  assist-min-damage: 4.0

bounty:
  enabled: true
  min-killstreak: 5   # 连杀 5 次后开始被挂赏金
  base: 20            # 第一次悬赏 20
  per-kill: 10        # 之后每多杀一人 +10
```

赏金存在内存里，重启清零——刻意不落库，避免悬赏变成长期负担。掉线不清空（防止重连躲悬赏），
但下线期间不能被击杀。

### 公共战场与约战

[桌面战报预览](assets/battle-desktop.png) · [手机战报预览](assets/battle-mobile.png) · [1.1.9 回归检查](docs/verification-1.1.9.md)

- **公共战场**每次入场最多抽查 16 个缓存点，优先避开最近 3 秒分配过的位置。距离偏好由 `spawn.safe-distance` 控制，默认 12 格，设为 0 关闭距离偏好。最近死亡点保留 30 秒，离线后清除。出生高度偏移至少 1 格。地形改动后请重新执行 `/map scan`。
- **战报**按公共地图结算。重生后可点击「查看战报」或「再来一局」。通过 `/link` 绑定网页后，玩家面板也能查看本局和最近五次非空结算中本人参加的对局。记录只保存在内存中，重启后清空。私人房间和约战不计入公共战报。
- **统计口径**只统计有效玩家对战伤害，致死伤害最多按剩余生命计算。连击要求 3 秒内连续命中同一玩家，受击后重计。箭命中率按有效命中的箭数计算。战斗收益包括击杀、助攻及实际领取的赏金。陪练击杀玩家不增加死亡数。战斗中断线按 `combat` 设置判定，符合条件时使用相同的奖励与反刷规则。
- **播报**由 `match-summary.enabled` 控制，`minimum-players` 按实际入场人数统计。将 `match-summary.rejoin-prompt` 设为 `false` 可关闭点击提示。个人战报查询独立于播报开关。
- **排位**每人每局消耗 10 点精力，计赛季 ELO。匹配按等待顺序优先找分差最小的可用对手，允许分差从 180 开始，每秒扩大 15，最多 650。**休闲**单独按顺序配对，不扣精力，不计赛季分。邀请按钮只对原邀请生效。约战双方不能通过私人房间菜单修改规则、踢出对方或拉入其他人。每秒重新检查队列，无需第三人加入触发。等待上限 `duel.queue-timeout-seconds` 默认 180 秒，0 表示不限时。

### 地图轮换 `rotation`

```yaml
rotation:
  enabled: true
  seconds: 600
  announce-seconds: 30
  mode: ORDER   # ORDER 按注册顺序；VOTE 切到票数最高的地图
```

Paper 启动时会尝试加载已注册且存在世界存档的地图。未加载、缺少大厅或随机出生点、区域正在重置或缺少必要快照的地图会跳过。没有合适的下一张图时保留当前地图和票数，自动轮换到期时让预约玩家进入当前战场。注册少于两张图时不启用轮换。

换图后公共战场玩家返回新地图大厅，已预约者自动进入战场。私人房间成员和约战观众不受影响。手动选择当前地图不会重复结算。

### 等级与名字 `level` / `display`

```yaml
level:
  base-exp: 100     # 升到 2 级需要 100 经验
  growth: 1.35      # 每级需求 = base-exp * growth^(等级-1)
  max-level: 50

display:
  nametag-level: true          # 头顶显示 [Lv.n]
  title-suffix: " <yellow>[%title%]</yellow>"
  health:
    enabled: true              # 头顶与 Tab 的血量条
    max-hearts: 10
```

等级不入库，由累计经验换算，避免两处数值漂移。

### 商店 `shop`

68 件默认商品，分成两页展示，价格按「一次击杀 = 5 硬币」定的。商店使用 6 行，
最后一行固定放余额、关闭与翻页按钮：

| 道具 | 价格 | 说明 |
|---|---|---|
| 金苹果 ×1 | 5 | 回血 + 抗性 |
| 迅捷药水 | 8 | 速度 I · 2 分钟 |
| 治疗药水 | 10 | 立即回 4 颗心 |
| 末影珍珠 ×1 | 15 | 位移，追击 / 逃命 |
| 箭袋扩容 | 20 | 箭上限 +1，**死亡后失效** |
| 力量药水 | 18 | 力量 I · 30 秒 |
| 金苹果 ×3 | 12 | 批量回血与抗性 |
| 再生药水 II | 16 | 再生 II · 10 秒 |
| 抗火药水 | 12 | 抗火 · 30 秒 |
| 跳跃药水 II | 10 | 跳跃提升 II · 30 秒 |
| 隐身药水 | 18 | 隐身 · 15 秒 |
| 伤害吸收药水 | 14 | 伤害吸收 · 30 秒 |
| 末影珍珠 ×3 | 35 | 三个末影珍珠 |
| 金色聊天前缀 | 40 | 聊天名前的金色标记 |
| 灵魂播报 | 40 | 阵亡文案 |
| 金色名字 | 50 | Tab 与聊天名字变金色 |
| 撕裂播报 | 60 | 击杀文案 |
| 富可敌国（称号） | 60 | 名字后显示 [富可敌国] |
| 不死图腾特效 | 80 | 击杀时绽放图腾粒子 |
| 杀戮之王（称号） | 80 | 名字后显示 [杀戮之王] |
| 渐变名字 | 120 | Tab 与聊天的渐变名字 |
| 雷霆 / 烈焰 / 爱心 / 灵魂 / 传送 / 爆炸击杀特效 | 65–110 | 6 种击杀粒子与音效 |
| 暴击星火 / 横扫冲击 | 70 | 命中时触发 |
| 爆裂退场 | 80 | 阵亡时触发 |
| 传送门进场 | 85 | 进入战场时触发 |
| 烈焰 / 末地烛光 / 爱心 / 女巫轨迹 | 60–80 | 箭矢飞行轨迹 |
| 虚空行者 | 95 | 新称号 |
| 音爆 / 樱花 / 冰晶 / 潮汐 / 烟火等 | 75–125 | 新增击杀、命中、阵亡、进场与轨迹特效 |

`features.yml` 中 `features.permanent-quiver: true` 可让箭袋扩容不再因死亡清零。

`combat.legacy-attack-sound` 会额外播放与 1.8 `random.successful_hit` 同素材的经典命中声。
音量、音调由 `legacy-attack-sound-volume` 与 `legacy-attack-sound-pitch` 调整；
原版 1.9+ 客户端预测攻击音无法通过 Bukkit 静默，因此这是听感补偿层。

普通商品配置在独立文件 `shop.yml`，加新道具不用改代码，往 `shop.items` 里加一段即可：

```yaml
shop:
  items:
    my_item:
      page: 0        # 0 = 第一页；每页可用 slot 0–44
      slot: 17
      material: GOLDEN_APPLE
      amount: 1
      price: 12
      name: "<gold>某个道具</gold>"
      lore: [ "<gray>价格：<gold>%price%</gold> 硬币</gray>" ]
      # potion-effect: SPEED / duration: 400 / amplifier: 0
```

**商店是「先下单、下场发放」**：大厅买的东西不进背包，等下次点「开始」时和装备一起发，
避免大厅囤货。待发放物品和箭袋扩容会写入玩家档案，服务器正常重启不会丢。

### 外观 `cosmetics`

10 类外观，效果定义在独立文件 `cosmetics.yml`；出售商品与分页在
`cosmetics-shop.yml`，用 `special: cosmetic` 关联效果 id。普通物品与特效商品已经拆成
两个 GUI：`/shop` 打开物品商店，大厅绿宝石或“我的外观”入口打开特效商店。

| 类型 | 作用 | 默认 id |
|---|---|---|
| `KILL_MESSAGE` | 击杀播报换成自己的文案 | `kill_blood` |
| `DEATH_MESSAGE` | 阵亡播报换成自己的文案 | `death_soul` |
| `KILL_EFFECT` | 击杀时放粒子 + 音效 | `effect_totem` |
| `HIT_EFFECT` | 命中玩家时触发粒子 / 音效 | `hit_crit`、`hit_sweep` |
| `DEATH_EFFECT` | 玩家阵亡时触发 | `death_explosion` |
| `SPAWN_EFFECT` | 进入战场时触发 | `spawn_teleport` |
| `PROJECTILE_TRAIL` | 箭矢飞行时持续显示轨迹 | `trail_flame`、`trail_end_rod` |
| `CHAT_EFFECT` | 聊天名字前的专属前缀 | `chat_gold` |
| `NAME_STYLE` | Tab / 聊天名字样式（头顶只能纯色） | `name_gold`、`name_rainbow` |
| `TITLE` | 名字后的 `[称号]` | `title_slayer`、`title_tycoon`、`title_void` |

已购买的外观落在玩家数据的 `cosmetics` 列，换服、重登都还在。

### 复活保护 `protection`

```yaml
protection:
  seconds: 3          # 进场后 3 秒免伤，0 = 关闭
  block-dealing: true # 保护期内也打不出伤害，防止贴脸输出
```

侧边栏可用 `%protection%` 显示剩余秒数。

### 战斗手感 `combat`

```yaml
combat:
  no-attack-cooldown: true
  attack-speed: 1024.0        # 拉到很高 = 没有 1.9+ 攻击间隔
  knockback-multiplier: 1.0   # 0.5 减半、1.5 加强
  tag-seconds: 15             # 战斗标记时长，期间禁止 /spawn、回大厅、开商店
  arrow-ground-seconds: 3     # 落地箭矢清除时间
```

### 假人 `bots`

```yaml
bots:
  enabled: true
  auto: true
  min-players: 3      # 在线少于 3 人时自动上假人
  count: 4
  archer-percent: 30  # 先抽 30% 骷髅弓箭手
  master-percent: 50  # 剩余僵尸中一半大师、一半新手
  master-damage: 4.0  # 新手固定 0
  archer-damage: 3.0  # 箭矢基础伤害
  archer-bow-power: 1 # 弓的 Power 等级
  silent: true
  respawn: true
  respawn-seconds: 5
  reward:
    master: { coins: 2, exp: 2 }
    novice: { coins: 1, exp: 1 }
    archer: { coins: 2, exp: 2 }
```

大师僵尸会近战追人，新手僵尸不设目标且伤害被取消；弓箭手是持弓的骷髅，
会主动锁定玩家并远程射击。箭矢也会识别玩家的“关闭假人”设置，不会伤到选择隐藏假人的玩家。
假人死亡后按原类型复活。击杀奖励：大师 +2/+2，新手 +1/+1，弓箭手 +2/+2。

### 组队与大厅物品 `team` / `lobby-items`

| 槽位 | 物品 | 作用 |
|---|---|---|
| 8 | 下界之星 | 开始游戏 |
| 7 | 指南针 | 组队界面 |
| 6 | 箱子 | 物品商店（仅大厅可用） |
| 5 | 绿宝石 | 外观商城 |
| 4 | 红石 | 返回大厅 / 跳服 |
| 3 | 比较器 | 设置（记分板、Tab、战斗提示） |
| 2 | 命名牌 | 个人设置（物品栏排列、假人开关、外观切换） |

## 侧边栏与 Tab

侧边栏每秒刷新，`/sb` 自己开关。每行都在 `scoreboard.lines` 里，支持这些占位符：

| 占位符 | 含义 | 占位符 | 含义 |
|---|---|---|---|
| `%player%` | 玩家名 | `%alive%` | 在战场人数 |
| `%status%` | 在场 / 待机 | `%health%` | 当前血量 |
| `%level%` `%exp%` | 等级 / 累计经验 | `%arrows%` `%arrows_max%` | 箭袋 |
| `%coins%` | 硬币 | `%bounty%` `%streak%` | 悬赏 / 连杀 |
| `%kills%` `%deaths%` `%assists%` `%kd%` | 战绩 | `%protection%` | 保护剩余秒数 |

最多 15 行，`" "`（一个空格）就是空行，`footer` 会接在 `lines` 后面。
Tab 列表支持 `%player% %online% %map% %countdown% %alive%`。

> 实现细节：每行用一个纯颜色码字符串当 entry（客户端看不见），真实文字放在 Team 前缀里，
> 刷新时只改前缀和分值，不会重建记分板、也不会闪。

## 网页控制台

插件内置一个 HTTP 服务（`com.sun.net.httpserver`，无第三方依赖），默认只监听 `127.0.0.1:8787`。

### 管理端

首次启动时，插件会生成管理令牌并尝试自动打开浏览器。手动打开时，请把下方占位符替换为 config.yml 中 web.token 的值。控制台只打印占位符。

```
http://127.0.0.1:8787/#token=<web.token>
```

| 功能 | 说明 |
|---|---|
| 开服向导 | 5 步填完即可开玩，每步都能回来改 |
| 表单分区 | 约 60 个常用配置项，不用手写 YAML |
| YAML 编辑器 | 行号、语法高亮、搜索、大纲 |
| 多文件编辑 | `config.yml` / `messages.yml` / `maps.yml` / `boards.yml` / `boost.yml` / `npcs.yml` |
| 保存保护 | 保存前先校验 YAML，写坏不会覆盖；保存后自动触发对应重载 |
| 自动保存 | 勾上后停手 1.2 秒自动写盘 |
| 数据库浏览 | 按击杀 / 硬币 / 经验 / 死亡 / 助杀翻排行（列名白名单，不接受任意 SQL） |
| 实时状态 | 在线人数、当前地图、假人、TPS、生效中的加成 |

管理 API 只接受请求头 `X-Token`。首页仍兼容旧的 `?token=` 链接，建议更新书签为 `#token=`，避免令牌出现在服务器访问日志中。远程访问时请开启 HTTPS，配置 `web.allowed-hosts` 并用防火墙限制来源。

YAML 编辑器用 `***` 遮盖敏感字段，保存时按完整路径保留原值。修改敏感键的路径时请重新填写值。包含锚点、重复键或复杂敏感值的文件请直接在服务器上编辑。

### 玩家面板

玩家在游戏里 `/link` 拿到 6 位绑定码（5 分钟内有效，只能用一次，重发后旧码失效），打开 `http://<服务器>:8787/me` 输码，
换一个 12 小时有效的玩家 token，之后可以查自己的战绩、装备或卸下已拥有的外观。

自定义客户端请用 `POST /api/link` 的表单正文提交 `code`，后续使用 `X-Player-Token` 请求头。每个 IP 每 5 分钟最多允许 10 次失败。

管理员用 `/litebrawl link <玩家名>` 可以替玩家代发码，适合「玩家说绑不上」的排查。

> 玩家 token 与管理端 token 是两套东西：玩家只能读自己的数据、只能动自己的外观，
> 碰不到服务器配置和数据库。

## 热更新

每次 GitHub Release 都会附带 `LiteBrawl-vX.Y.Z.hotfix`：默认不修改游戏数值，只发送
加载提示；服主可解压修改 `hotfix.yml` 后重新打包。Custom 版发布流程通过
`HOTFIX_PRIVATE_KEY`（Base64 PEM 私钥）签名后上传。

`plugins/LiteBrawl/HotFix/*.hotfix`（其实是 zip）可以在不重启的情况下改变行为。v2 格式：

> 出于安全考虑，`hotfix.auto-load` 默认关闭。热更新可以执行控制台命令和加载新类，
> 等同安装插件，只应手动加载完全可信的文件。旧版配置首次升级时，如果原本开启了自动加载，
> 会安全迁移为关闭一次；确认来源可信后可手动重新打开。

```yaml
id: balance-tweak
api: 2
description: 平衡性调整
enabled: true
requires: "1.4"              # 主版本不匹配就拒绝加载
load-after: [other-id]       # 依赖
rules:                       # 覆盖 config.yml 的键，立刻生效
  bounty.base: "+15"         # +N / -N 在现有值上增减
  kit.arrow-regen-seconds: 3 # 直接写值 = 覆盖
  some.old.key: remove       # 删掉这个键
actions:                     # 加载后执行一次
  - "console:say hotfix applied"
  - "broadcast:<gold>热更新已生效</gold>"
module: com.example.MyPatch  # 可选：新类名的模块（独立 ClassLoader）
options:
  foo: bar
```

| 命令 | 作用 |
|---|---|
| `/lb hotfix <文件名>` | 应用（不带扩展名也行） |
| `/lb hotfix list` | 列出已加载的（描述、规则数、是否含模块） |
| `/lb hotfix info <id>` | 详情：来源、加载时间、每一条覆盖的键值 |
| `/lb hotfix check <文件名>` | **只校验不加载** |
| `/lb hotfix reload <id>` | 卸载后重新加载 |
| `/lb hotfix reloadall` | 重新加载全部 |
| `/lb hotfix export <id>` | 把当前覆盖导出成新 `.hotfix`（固化调好的数值） |
| `/lb hotfix unload <id>` | 卸载并**还原被覆盖的配置** |

支持的动作：`console:<命令>`、`broadcast:<文本>`、`title:<主>|<副>`、`sound:<音效名>`。

**能力边界（JVM 限制，不是实现取巧）**：能热改配置、执行命令、加载**新类名**的模块；
不能替换已经加载过的类（比如改 `GameService` 的逻辑），那种必须重启。

已加载的 `rules` 在 `/litebrawl reload` 后会继续生效；两个同时加载的热更新不允许覆盖同一个配置键，
避免卸载其中一个时误删另一个的改动。

## 加成与反刷分

### 双倍加成 `boost`

三种开启方式：`/lb boost start` 手动、`/lb boost schedule add` 每天定时、以及配置里的触发器。

```yaml
boost:
  triggers:
    killstreak:
      enabled: true
      streak: 10        # 有人连杀 10 次时自动开
      seconds: 300
      multiplier: 2.0
      once: true
      types: [ coins, exp ]
    player-count:
      enabled: false
      count: 8          # 在线满 8 人时开
      seconds: 600
      multiplier: 2.0
      types: [ coins, exp ]
```

### 反刷分 `anti-farm`

```yaml
anti-farm:
  enabled: true
  window-seconds: 600   # 窗口内反复杀同一个人
  decay: 0.5            # 第 2 次 50%、第 3 次 25%
  min-factor: 0.1       # 最低保留 10% 收益
```

## 数据存储

```yaml
storage:
  type: SQLITE            # 或 MYSQL
  save-interval-seconds: 300
  mysql:
    host: 127.0.0.1
    port: 3306
    database: litebrawl
    table: litebrawl_profiles
```

- `SQLITE`（默认）：`plugins/LiteBrawl/litebrawl.db`，零配置
- `MYSQL`：表会自动 `CREATE TABLE IF NOT EXISTS`
- **切换存储类型需要重启**，`/litebrawl reload` 不会重建连接

表结构：

```sql
uuid        VARCHAR(36) PRIMARY KEY,
name        VARCHAR(32),
coins       BIGINT,
experience  BIGINT,
kills       INT,
deaths      INT,
assists     INT,
updated_at  BIGINT,
cosmetics   TEXT NOT NULL,                      -- 已拥有 + 已装备
settings    VARCHAR(512) NOT NULL DEFAULT '',   -- 个人开关
quiver_bonus INT NOT NULL DEFAULT 0,            -- 当前生命周期的箭袋扩容
pending_items TEXT                              -- 已购买、待下局发放的物品
```

旧库启动时会自动补齐新列，并将 MySQL 旧表的 `cosmetics` 从 `VARCHAR(512)` 升级为
`TEXT`，不需要手工迁移。

周期榜（日 / 周 / 月 / 年）单独一张 `litebrawl_profiles_period` 表，按 `period_key` 分区，
不会污染总榜数据。

周期数据会不断累积，插件**每 6 小时自动清理一次**结束时间超过
`storage.period-retention-days`（默认 180 天）的历史周期；判断用的是周期的**结束**时间，
所以当前正在累积的那一期永远保留（年榜不会在年中把自己删掉）。设为 `0` 关闭清理，
`/litebrawl status` 能看到当前生效的保留天数。

### 自动备份

```yaml
backup:
  enabled: true
  interval-hours: 24    # 每 24 小时一次；0 = 只手动备份
  keep: 10              # 只保留最近 10 份
  include-database: true
```

备份打到 `plugins/LiteBrawl/backups/` 下的 zip，内容是 6 个配置文件 + 数据库快照。
数据库用 SQLite 的 `VACUUM INTO` 导出，**服务器运行中也能拿到一致的副本**，
不需要停服。手动 `/litebrawl backup now`，查看 `/litebrawl backup list`。
MySQL 模式不会导出数据库（进程内无法安全导出），需要的话请用 `mysqldump`。

## 跨服

当前默认 `proxy.mode: NONE`，即单服运行。跨服跳转已经实现 Bungee 插件消息通道：

```yaml
proxy:
  mode: BUNGEE          # NONE / BUNGEE
  default: lobby        # /play 不带参数时跳这里
  servers: [ lobby, brawl1 ]
```

Velocity 需要在 `velocity.toml` 里开启 `bungee-plugin-message-channel = true`。
玩家信息转发（`modern` 模式）是另一件事，配法见 PaperMC 文档。

## 插件接口

### 本地扩展 JAR

扩展目录固定为 `plugins/LiteBrawl/extensions/`（Custom 版对应
`plugins/LiteBrawl-Custom/extensions/`），不会联网下载或从网页上传。

扩展 JAR 根目录需要 `litebrawl-extension.yml`：

```yaml
id: example-tools
name: Example Tools
version: 1.0.0
api: 1
main: com.example.litebrawl.ExampleExtension
```

主类实现 `com.litebrawl.extension.LiteBrawlExtension`。`ExtensionContext` 提供：

- 扩展独立数据目录与 `config.yml`
- 自动随卸载解除的 Bukkit 事件监听器
- Paper 顶层命令、补全和控制台/玩家发送者
- 同步、延迟与异步调度器

管理命令：`/lb extension list|load <jar>|unload <id>|reload <id>|info <id>`。
权限节点为 `litebrawl.extension`。完整示例见 `tools/extension-example/`。
扩展 JAR 上限为 64 MB / 解压 256 MB / 4000 个 class；加载前会记录 SHA-256。
扩展代码权限等同普通 Bukkit 插件，只安装可信来源的 JAR。

完整开发文档：[docs/EXTENSION_DEVELOPMENT.md](docs/EXTENSION_DEVELOPMENT.md)。

### PlaceholderAPI

安装 PlaceholderAPI 后会自动注册 `litebrawl` expansion，不需要额外下载。
常用占位符：

| 占位符 | 内容 |
|---|---|
| `%litebrawl_coins%` | 硬币 |
| `%litebrawl_level%` / `%litebrawl_exp%` | 等级 / 累计经验 |
| `%litebrawl_exp_left%` / `%litebrawl_exp_required%` / `%litebrawl_exp_percent%` | 距下一级经验 / 本级需求 / 本级进度 |
| `%litebrawl_kills%` / `%litebrawl_deaths%` / `%litebrawl_assists%` | 战绩 |
| `%litebrawl_kd%` / `%litebrawl_streak%` / `%litebrawl_bounty%` | K/D / 连杀 / 悬赏 |
| `%litebrawl_playing%` / `%litebrawl_alive%` / `%litebrawl_team%` | 战场状态 / 在场人数 / 队伍 |
| `%litebrawl_map%` / `%litebrawl_online%` / `%litebrawl_max_players%` | 地图与在线人数 |
| `%litebrawl_countdown%` / `%litebrawl_join_locked%` | 换图倒计时 / 是否已锁定加入 |
| `%litebrawl_weapon_name_sword%` / `%litebrawl_weapon_name_bow%` | 自定义剑名 / 弓名 |

安装 NoCheatPlus 时，LiteBrawl 会自动只豁免 `FIGHT_SPEED` 与
`NET_ATTACKFREQUENCY` 两项，避免无攻击冷却造成误判；Reach、方向、移动等检查仍保持启用。
可以通过 `compatibility.nocheatplus: false` 关闭自动接入。

### 公开事件

附属插件可以监听 `com.litebrawl.api.event`：

- `LiteBrawlJoinEvent`：发装备和传送前触发，可取消。
- `LiteBrawlKillEvent`：玩家死亡结算后触发，包含击杀者、死者、硬币、经验和赏金。
- `LiteBrawlPurchaseEvent`：扣款前触发，可取消。
- `LiteBrawlMapSwitchEvent`：活动地图切换后触发。

## 已知限制

- 默认运行与实测版本是 Paper 1.21.1；源码 API 基线为 1.21，并已用 1.21.11 API 编译通过。
  其他 1.21.x 小版本可用 `mvn -Dpaper.version=<版本>-R0.1-SNAPSHOT package` 单独验证，
  但未做逐版本真实服务端回归
- `/map scan` 是主线程分帧扫描（每 tick 1 个 chunk），半径开很大时会占用 tick 时间，
  建议单次不要超过 300
- 方块、生物、液体、箭袋与即死方块规则只作用于已注册地图世界；即死方块只判定战场内玩家。
  建造请用 `litebrawl.bypass.build`；**这个权限不会**让你免疫即死方块，
  免疫要单独给 `litebrawl.bypass.lethal`（默认关闭）
- 头顶铭牌无法做渐变（客户端只接受单个队伍颜色），`NAME_STYLE` 的渐变只在 Tab 和聊天里生效
- 热更新不能替换已加载的类
- 升级插件时注意 Paper 的 remap 缓存：新 jar 用**同一个文件名**时，服务端可能复用
  `plugins/.paper-remapped/` 里的旧缓存（日志不再出现 `Remapping plugin ...`），
  表现是「换了 jar 但行为没变」。改文件名或先停服删掉那个缓存

## 开发与验证脚本

`tools/` 里是开发期用的离线校验脚本，不参与打包：

| 脚本 | 作用 |
|---|---|
| `YamlSmoke.java` | 用 snakeyaml 校验 `config.yml`，检查商品数量与关键段 |
| `StorageCheck.java` | 校验 SQLite 列顺序与迁移 SQL |
| `SqlSmoke.java` | 造临时库跑一遍读写往返 |
| `DbSeed.java` / `DbPurge.java` / `DbTables.java` / `DbCheck.java` | 造测试数据、清测试数据、看表结构 |
| `ChatFormatCheck.java` | 离线渲染聊天格式，确认 MiniMessage 标签不泄漏 |
| `HealthCheck.java` | 离线渲染血量条 |
| `WebCheck.cjs` | 校验 `web/index.html` 的内联 JS 语法与高亮函数 |
| `rcon.ps1` | 极简 RCON 客户端，方便脚本化下发命令 |

跑法示例（不需要启动服务端）：

```bash
java -cp ~/.m2/repository/org/yaml/snakeyaml/2.2/snakeyaml-2.2.jar \
     tools/YamlSmoke.java src/main/resources/config.yml
node tools/WebCheck.cjs
```

## 许可证

[MIT](LICENSE)。

第三方依赖遵循各自的协议，本项目只在编译期引用 / 打包分发，不改动它们的源码：

| 依赖 | 用途 | 是否打包进 jar |
|---|---|---|
| Paper API | 服务端接口 | 否（编译期 `provided`） |
| Adventure | MiniMessage 文本渲染 | 否（Paper 自带） |
| snakeyaml | YAML 解析 | 否（Paper 自带，经 Bukkit API 使用） |
| sqlite-jdbc | SQLite 驱动 | 是 |
| mysql-connector-j | MySQL 驱动 | 是 |
