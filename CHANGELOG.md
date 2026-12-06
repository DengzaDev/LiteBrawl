# 更新日志

本文件同时用作 GitHub Release 的发布说明。

---

## 1.1.1-Release

发布日期：2026-12-06

把 1.1.0 删掉的**热更新机制恢复回来**，但不是原样搬回——**默认关闭**、
**动作面收紧**、**命令白名单化**，并且**老的补丁包全部作废，需要重新签名**。

单元测试从 309 个增加到 **325 个**（新增 `HotfixWiringTest` 17 例：默认关闭、老键被忽略、
权限节点分档、出货示例补丁可加载等接线行为）。

### Breaking：恢复热更新（与 1.1.0 的「移除热更新」相反）

- **热更新机制重新可用**：新增 `com.litebrawl.hotfix` 包（策略 / 验签 / 摘要 /
  动作执行器 / 加载器），补丁目录固定为 `<数据目录>/HotFix/`，
  `/lb hotfix` 子命令与网页面板的「热更新」统计块一并恢复。
  **但默认是关的**：`hotfix.enabled` 默认 `false`、`hotfix.load-on-start` 默认 `false`，
  不开开关的行为和 1.1.0 完全一样（只能停服 → 换 jar → 起服）。
- **老键 `hotfix.auto-load` 被忽略并告警**：1.1.0 之前用过这个键的服主，
  配置不会报错，但**也不会再生效**，启动时控制台会明确提示改用新键
  `hotfix.load-on-start`。这是刻意不兼容的，避免「以为开了其实没开」。
- **补丁必须重新签名**：补丁包统一走 Ed25519 签名（`tools/hotfix-sign/HotfixSigner.java`
  提供 `keygen` / `sign` / `verify` / `inspect`），公钥写在
  `hotfix.public-key-file` 指定的文件里。**1.1.0 之前签发过的补丁包一律拒绝**，
  必须用新工具重新签。
- **动作面从「什么都干」收成白名单**：补丁能做的动作限于
  `notify` / `broadcast` / `title` / `actionbar` / `msg` / `cmd-as` / `delay` 等有限几种；
  `cmd-as` 只能执行 `lb` 与 `maps` 的 8 条白名单命令**且不带任何额外参数**
  （挡掉 `lb coins give` 改资产、`lb boost start` 改倍率），
  且目标玩家必须是 OP——**三档都强制**，比原版更严。
  通知类动作里的 MiniMessage `click` 事件会被剥除，避免「补丁点一下就跑命令」。
- **分三档**（`hotfix.level`：`strict` / `balanced` / `permissive`，默认 `balanced`），
  改档位是改配置，不用换 jar。`permissive` 不验签，但代码补丁与任意
  console / cmd-as 依然要开 `hotfix.allow-code-patches` 等开关才放行。
- **`/lb hotfix` 走独立权限节点** `litebrawl.hotfix`（默认 `op`），
  与其它管理命令的 `litebrawl.admin` 分开，方便给「只管补丁」的人单独授权。
- **Custom 版只给 L1**：`strict` / `balanced` 依赖的类加载器隔离在 Custom 版上不成立，
  Custom 仓的适配是下一轮单独的任务。
- 网页面板恢复「热更新」格子与只读列表；state JSON 的 `hotfixes` 字段保持
  逗号分隔字符串的老形态，老脚本不用改。

> 服主手册见 [`docs/hotfix.md`](docs/hotfix.md)，含投放流程、签名步骤、档位选择
> 与常见拒绝原因。

### 测试

- **新增 `HotfixWiringTest`（17 例）**：盯住接线层的三个最容易翻车的地方——
  默认必须是关的（`hotfix.enabled` 与 `hotfix.load-on-start` 都关，关着时连
  `HotFix/` 目录都不建）、老键 `hotfix.auto-load` 必须被忽略、
  `/lb hotfix` 必须走独立的 `litebrawl.hotfix` 权限节点；
  外加一条「出货示例补丁能被加载器接受」，防止示例与实现漂移。
- **`LangFileCoverageTest` 的扫描规则加固**：原来只认「键是第一个参数」的调用形态，
  而本仓库最常见的 `send(收件人, "键")` 写法根本扫不到——等于护栏只挡了一半。
  现在按「键是第一个 / 第二个参数」分成两条规则，覆盖 229 个键，
  全仓库核对下来没有缺失。

### 升级提示

- **默认什么都不用做**：不开 `hotfix.enabled` 就是个普通版本，配置结构、
  数据库结构、命令、权限全都没变，覆盖 jar 即可。
- **想用热更新的服主**：在 `config.yml` 里开 `hotfix.enabled: true`，
  生成密钥对、把公钥写进 `hotfix.public-key-file` 指定的文件，
  再把签好的 `.hotfix` 丢进 `plugins/LiteBrawl/HotFix/`。
- 1.1.0 期间留下的 `HotFix/` 目录不会被加载，控制台会提示里面有多少个补丁
  **需要重新签名**（目录不会自动删）。
- 老的 `hotfix.auto-load` 配置项留着不影响，但请改成 `hotfix.load-on-start`。

---

## 1.1.0-Release

发布日期：2026-12-06

三条线合到这一版：**补齐一局的闭环**、**审计与加固批的 24 项修复**、
**第三轮排查的 15 个问题**，并且**移除了热更新机制**。

单元测试从 27 个增加到 **178 个**（31 个测试类）。

### Breaking：移除热更新

- **热更新机制整体删除**：`hotfix/` 包（`HotfixLoader` / `HotfixModule`）、`HotFix/` 目录、
  `.hotfix` 文件、`/lb hotfix` 命令、网页面板的「热更新」统计块、
  state JSON 的 `hotfixes` 字段、`config.yml` 的 `hotfix:` 段、release workflow 的
  `.hotfix` 打包与附件，全部删除。
- **`/lb hotfix` 只留一行提示**：敲它会回「本版本不支持热更新，更新只能冷重启
  （停服 → 换 jar → 起服）」，不再静默无反应。
- **更新方式只有一种**：停服 → 换 jar → 起服。
  游戏内 `/lb reload` 只重读 `config.yml` / `messages.yml`，**不重载已加载的类**。
- 兼容性：老 `config.yml` 里的 `hotfix.auto-load` 留着不会报错（Bukkit 不校验未知键）；
  老 `HotFix/` 目录不再被加载，控制台会提示可以删掉；数据库、权限、命令注册全无影响。

### 新增：补齐一局的闭环

四项功能都只对 `maps.yml` 登记的地图世界生效，全部有开关与默认值；
新配置项与 `messages.yml` 新键都带默认值，老配置加载不受影响。

- **连杀阶梯与多杀播报**（S1）：首杀 + 3/5/10/15/20 杀各有独立文案与音效；
  5 秒窗口内的连续击杀额外播报双杀 / 三杀 / 四杀。分级播报（默认 ≥5 杀全服、
  <5 杀只给自己，≥10 杀额外发 Title）。连杀计数与赏金解耦，互不影响。
- **自动再进场**（S4）：`respawn.auto.enabled`（默认关闭）+ `delay-seconds`（默认 3 秒）。
  退出、被踢、切图、插件关闭、主动回大厅都会取消排队；用令牌保证只传送一次。
- **战斗结算**（M2）：纯内存统计本局伤害 / 击杀 / 命中 / 最长连击 / 存活时长 / 硬币收支，
  `CHAT`（默认）/ `GUI` / `OFF` 三种呈现方式。统计口径写在 `RoundStats` 注释与
  [`docs/core-loop.md`](docs/core-loop.md) 里。
- **观战**（M1）：`spectate.enabled`（默认关闭）/ `seconds`（默认 30）/ `follow-killer`。
  死亡后切 spectator 模式并锁定击杀者，`/spawn` 或超时回大厅；观战期间不计存活、
  不会被陪练假人锁定。**观战与自动再进场互斥**：同一时刻只会有一种生效。

### 修复：审计批 19 项（V2–V6、D1–D14）

**丢数据 / 卡顿**

- **商店待发放物品与箭袋扩容改为随 Profile 持久化**（D1）：新增 `pending_items`、
  `quiver_bonus` 两列，启动时 `ALTER TABLE` 自动补列，老库不用清库。
  死亡不再清空箭袋扩容，避免反复付费。
- **主线程不再同步 JDBC**（D2）：`ProfileService.get` 只读缓存（占位对象 + 异步载入 +
  未载入禁写）、榜单定时刷新异步化、网页 handler 去掉 `callSync` 包 JDBC，
  `/board` 与 `/top` 改异步取数。
- **世界规则 / 方块保护 / 生物清理只对 `maps.yml` 登记的世界生效**（D3）：
  `applyWorldRules`、`ProtectionListener` 的九个事件、`MobCleanupService` 三处加了同一道校验。

**漏洞**

- **网页后台 Host 校验**（V2）：按网卡与新增的 `web.allowed-hosts` 判断（默认空；只认字面量 IP）。
- **`/api/set`、`/api/save` 接入 `requirePost`**（V3）。
- **`readBody` 按 Content-Length 精确读满，长度不符即拒绝**（V4）。
- **敏感值掩码按 YAML 路径匹配，并保留行内注释**（V5）。
- **`stop()` 关闭线程池；空 token 告警限频**（V6）。

**缺陷**

- 邀请校验队长 UUID（D4）、NPC id 单调递增（D5）、退出时清理反刷分 / 赏金 / 战斗标签 / 投票（D6）、
  扣款由 `takeCoins` 返回值决定（D7）、先保存再移出缓存（D8）、无击杀者时只清连杀保留赏金（D9）、
  reload 补 `maps.load()` 并保留轮换倒计时（D10）、商品 key 大小写一致（D11）、
  三处只读视图（D12）、删除死配置并加启动告警（D13）、还原临时切换的创造模式（D14）。
- **地图**：创建成功后把创建者传送到该图出生点（未设出生点则传到世界默认点并明确提示）；
  同一世界可注册多张地图（id 自动加后缀），`/map setspawn` 支持指定地图 id。

### 修复：加固批 5 项（N1 / N2 / N6 / N9 / N13）

- **读库失败不再被当成「新玩家」**（N1）：Profile 改成三态（未载入 / 已载入 / 载入失败），
  占位档案不再被授权写库；读库失败时保留磁盘上的旧存档，不拿空数据覆盖。
- **`pending_items` 加上限、列类型放宽**（N2）：`VARCHAR(4096)` → `TEXT`，待发放条目数设上限，
  并处理 MySQL / SQLite 的方言差异。
- **先落库后发放**（N13）：`consumePending` 不再是「先发后落库」，改成先落库成功再发放。
- **同源校验**（N6）：`requirePost` 的 Origin 不再只认回环地址，按 `web.allowed-hosts` 判定。
- **原子写**（N9）：`/api/save` 与 `/api/file` 的落盘改成临时文件 + 原子替换，不再写一半。

> 逐项根因、改法与验证方式见 [`docs/hardening.md`](docs/hardening.md)。

### 修复：第三轮排查 15 项

- **网页后台保存 config.yml 会把口令写成 `***`**（R1）：`/api/config` 的保存路径漏了
  「掩码还原」，管理员改任意一行保存后 `web.token` 变成 3 个字符、MySQL 密码变成 `***`，
  下次冷重启插件连不上库自禁。现在保存前先把仍是掩码的行还原成磁盘上的原值。
- **反代后面限速连坐全服**（N10）：绑定码限速只用连接来源地址，反代后所有人都是
  `127.0.0.1`，一个人打满就把全服一起 429。现在可信反代时改用 `X-Forwarded-For`
  的最后一跳。网页的 `web.*` 配置也改成 `Settings.reload()` 时一次抓好，请求路径只读字段。
- **chunked 请求体能把网页线程卡死**（N14）：没有 `Content-Length` 的请求体一律拒收。
- **拔线就能脱战、洗赏金**（N5）：退出不再清战斗标签（重连后 30 秒内仍然算战斗中），
  赏金也保留（只清连杀），由「5 分钟扫一次、清 30 分钟无活动」的内存治理兜底。
- **管理员发的硬币会被载入覆盖**（N4）：玩家数据还在异步载入时的改动现在记成增量，
  hydrate 时叠加到库里的真值上，而不是整体赋值盖掉。
- **秒退会留下幽灵档案**（N3）：下线后那次还在飞的载入不再把档案塞回缓存。
- **进战场会把主线程按住最多 5 秒**（R3）：「至多一次」的判据从同步落库换成批次号，
  取件与落库都在后台线程完成，主线程零等待。
- **狂点全息榜能把磁盘和数据库压垮**（R2）：点击加 1 秒冷却，保存改成去抖 + 原子写 + 后台写盘。
- **榜单刷新定时器与主线程撞车会 CME**（N7）：定时器改到主线程抓快照，
  面板注册表换成并发安全实现。
- **`/map scan` 跨图写坐标**（N8）：扫描回调写回「正在扫描的那张图」，
  扫描进行中拒绝 `/maps select`。
- **创造模式踩即死方块后残留**（N11）：玩家退出时清掉临时切换的游戏模式，
  停服时全部还原，记录 60 秒过期。
- **`MapService.all()` 暴露内部注册表**（N12）：改成返回不可变快照。
- **大厅里 /kill 会被观战/自动再进场卷走**（R4）：两处都改成要求「确实在战场上」。

### Custom 版

- **bin 产物缺类不再新旧混版**（R5）：bin 版模式下核心类找不到就整体降级回 jar 内置核心，
  日志写明缺哪个类，不再出现两个版本的 `com.litebrawl.*` 同时存在。
- **serverRoot 推导与 jar 列表缓存**（R6）：服务端根目录按「世界容器父目录 → `user.dir` →
  数据目录上级目录」逐个校验推导，推不出就不加 `libraries/`；
  `libraries/`、`versions/` 的 jar 列表按 mtime 缓存，不再每次启动全量 walk。

### 升级提示

- **只能冷重启**：停服 → 换 jar → 起服。本版本没有热更新，也不再有 `/lb hotfix`。
- 配置结构没有变化：老 `config.yml` / `messages.yml` 可以直接沿用，
  新增的配置项都有默认值。
- 数据库会自动 `ALTER TABLE` 补列，**不需要清库**；老 `HotFix/` 目录不再被加载，
  控制台会提示可以删掉。
- `plugins/.paper-remapped/` 里的旧 remap 缓存建议一并删掉，避免「换了 jar 但行为没变」。

---

## 1.0.4-Release

发布日期：2026-12-04

这一版全部是「用起来才发现的问题」和一轮源码审查的加固，**没有配置结构变更**，覆盖 jar 即可。

### 修复

- **头顶不显示 `[Lv.n]` 与称号**：侧边栏给每个玩家分配了独立记分板，
  而队伍被注册在主记分板上，Minecraft 只渲染「玩家当前那块板」上的队伍。
  现在队伍写到玩家实际使用的记分板上，并为他能看到的每个在线玩家都建一遍。
- **`/maps select` 不传送玩家**：手动切图只改了 activeId，只有自动轮换那条路会传送。
  现在切图统一走 `afterMapSwitch()`（应用世界规则 + 全员送回新地图大厅）；
  目标图没设出生点时会明确提示「玩家不会被传送」，不再无声失败。
- **NPC 能用命名牌改名**：NPC 本质是盔甲架，原版命名牌对它有效。
  现在双事件拦截 + 每 2 秒定时校正兜底，最多显示 2 秒错误名字。

### 新增

- **`/lb build` 建造模式**：地图默认全锁，管理员输入一次开启、再输入一次关闭，
  只在内存记录、重启自动回到关闭。`litebrawl.bypass.build` 的默认值同步改为 `false`
  （否则 OP 本来就能建，这个开关就没意义）。
- **昼夜更替 / 天气轮换**（`config.yml`）：

  ```yaml
  world:
    day-night-cycle: false   # true = 时间自然流逝
    weather-cycle: false     # true = 会自己下雨打雷
  ```

  默认都关闭（地图保持静态）。开服、`/litebrawl reload`、切换地图三处都会重新应用。

### 行为调整

- **大厅禁止互殴**：原来只判断受害者，大厅玩家被打会直接放行。
  现在双方都必须在战场内才允许 PVP。
- **禁用横扫之刃**：`ENTITY_SWEEP_ATTACK` 直接取消，主目标照常受伤、旁边的人不受伤。
- **禁用暴击加成**：按原版六个条件（下落中、不在地面、不在载具、非疾跑、冷却已满、未失明）
  识别后把 1.5 倍加成还原掉。普通攻击音效不受影响，只是不再有暴击的 crit 音效。

### 安全与稳定性（源码审查反馈）

| 问题 | 处理 |
|---|---|
| Profile 并发保存读到撕裂数据，甚至抛 `ConcurrentModificationException` | 所有字段读写加锁；保存走不可变 `Snapshot`；新增 `revision` 版本号，保存期间有修改不清脏标记；`ownedCosmetics()` 返回副本 |
| 热更新失败回滚不完整（模块失败时配置已生效） | 先准备模块再动配置；`module.enable()` 失败时回滚配置并关闭 ClassLoader；`catch` 分支同样回滚 |
| ZIP Slip（条目可用 `../` 越界写文件） | `resolveSafe()` 规范化后校验仍在缓存目录内；另加 2000 个 class / 32 MB 解压上限 |
| `/api/*` 请求体无大小限制 | 统一 `readBody()`，超过 1 MB 直接返回 HTTP 413 |

### 测试

单元测试从 17 个增加到 **25 个**，新增：

- `ProfileConcurrencyTest`：2000 次并发快照不抛 CME、快照不可变、版本号语义、集合返回副本
- `HotfixPathTest`：`../` 穿越全部拒绝、正常路径通过、目录内回退允许、空值拒绝

---

## 1.0.3-Release

发布日期：2026-11-01

### 热更新能力扩展

热更新不再只能改数值，现在能写出一整套"临时活动"逻辑：

**四种新动作**

| 动作 | 作用 |
|---|---|
| `msg:<玩家\|all>:<文本>` | 私聊指定玩家或全服广播，支持 MiniMessage |
| `actionbar:<文本>` | 全服动作栏提示 |
| `cmd-as:<玩家>:<命令>` | 以该玩家身份执行命令（受其权限限制） |
| `delay:<秒>:<动作>` | 延迟执行，可嵌套，做"先播报、3 秒后开战"这类节奏 |

**列表规则**

```yaml
rules:
  spawn.lethal-blocks+: [ SLIME_BLOCK ]         # 临时多加一个即死方块
  spawn.lethal-blocks-: [ BAMBOO_MOSAIC_SLAB ]  # 临时去掉一个
```

键名以 `+` / `-` 结尾表示对列表追加 / 移除，不用把整份列表抄一遍。

**到点自动关闭**

```yaml
auto-disable-after: 600   # 10 分钟后自动卸载并还原被覆盖的配置
```

**修复**：同一路径上同时写 `+` 和 `-` 时，原来各自从配置文件原值出发，
后处理的那条会把先处理的整个覆盖掉（实测表现为"该移除的没移除"）。
现在改为基于本次已累积的结果计算。

### 文档

- 新增 [`COMPAT.md`](https://github.com/DengzaDev/LiteBrawl/blob/main/COMPAT.md)：
  1.8 ~ 1.21 的兼容方案、降级矩阵与分阶段实施计划
  （含"1.8 没有竹子方块，核心玩法需换默认方块"这类硬约束）

### 发布流程

- Release 说明改为只截取当前版本那一节，不再把整份 CHANGELOG 搬上页面
- Release 附件包含 **`LiteBrawl-TestServer-<版本>.zip`**：
  Paper 1.21.1 + 已装好的插件 + `start.bat` / `start.sh` + 离线版《快速上手》页面，
  解压后改 `eula.txt` 就能跑（Linux / macOS 也适用）

### 升级提示

从 1.0.2 直接覆盖 jar 即可，**配置结构与玩家数据结构都没有变化**。

---

## 1.0.2-Release

发布日期：2026-11-01

包含 1.0.1 发布后的全部补丁，另外新增工程质量、数据安全与开源配套。

### 新增：完整备份

- `/litebrawl backup now` 生成一份 zip：6 个配置文件 + 数据库
- 数据库用 `VACUUM INTO` 导出一致副本，**服务器运行中也能安全备份**
- 自动备份：`backup.interval-hours`（默认 24 小时一次）、`backup.keep`（默认保留 10 份）
- `/litebrawl backup list` 查看已有备份；网页控制台的「备份」按钮也走同一套逻辑
- MySQL 模式不会导出数据库（进程内无法安全导出），需要时请用 mysqldump

### 新增：工程保障

- **构建 CI**：每次 push / PR 自动跑 `mvn -B verify`，编译不过或测试挂了会直接标红
- **17 个单元测试**：覆盖周期键与清理判定、外观/设置序列化往返、占位符替换
  （都不依赖服务端，`mvn -B test` 就能跑）
- 其中一条 `y:<今年>` 的用例专门守住「周期清理不能误删当年年榜」

### 新增：开源配套

- `CONTRIBUTING.md`：环境、代码结构、约定、提 PR 前的检查清单
- Issue 模板（Bug 报告 / 功能建议）与 PR 模板
- `README.en.md`：英文说明，海外用户能看懂项目是什么

### 改动

- Release 附件新增 **`LiteBrawl-TestServer-<版本>.zip`**：Paper 1.21.1 + 已装好的插件 +
  一键启动脚本 + 离线版《快速上手》页面，解压改 `eula` 就能跑
- 网页控制台的「网络/存储」分区补上 **MySQL 密码**输入框
  （显示 `***` 表示不修改，留空即清空）
- `/litebrawl backup` 加入管理命令帮助

### 修复

1.0.1 发布后累计修复 9 项，详见下方 1.0.1 的「发布后补丁 / 自检修复」两段。

---

## 1.0.1-Release · 首个公开发布

发布日期：2026-11-01

> **发布后补丁（不改变版本号）**
>
> - 周期榜历史数据自动清理：新增 `storage.period-retention-days`（默认 180 天），
>   每 6 小时按周期**结束**时间清理一次，当前累积中的那一期不受影响
> - 网页配置接口对 `storage.mysql.password`、`web.token` 等敏感项返回 `***`；
>   把 `***` 提交回来不会覆盖真实值（提示「N 项敏感字段保持不变」）
> - 网页绑定码与玩家令牌增加每分钟过期清扫，此前只在被使用时才删除，长期开服会缓慢涨内存
> - `/litebrawl status` 新增「周期数据保留」一行，方便确认清理是否生效
>
> **自检修复**
>
> - 绑定码与玩家令牌改成「先写过期时间、再写值」，
>   修复清扫任务可能把刚发出去的码当成孤儿删掉的竞态
> - 玩家数据加载改为「已有缓存优先」，避免异步加载与主线程并发时
>   用数据库旧值覆盖内存里刚加的硬币 / 经验
> - 击杀与死亡的周期统计改为后台写库（四个周期键仍在主线程算好，
>   跨午夜不会分裂到两天），不再阻塞主线程
> - `/litebrawl bot spawn` 在地图未注册或没有出生点时给出具体原因，
>   不再只报「已生成 0 个假人」
> - `/litebrawl hotfix check` 的规则数改为只统计叶子键，与 `hotfix list` 一致
> - `/api/action` 遇到未知动作返回 400，不再用 200 冒充成功

面向 **Paper 1.21.1 / Java 21** 的小型大乱斗插件。玩家点一下就开始，随机丢到地图里一颗绿宝石块上，
人人同一套铁装、4 支会自动补充的箭，踩到竹马赛克直接死。击杀攒硬币和经验，连杀会被挂赏金，
攒够了买药水和外观，地图到点自动轮换。

自带侧边栏、Tab、全息排行榜、陪练假人、功能 NPC，以及一个跑在本机的网页控制台——
改配置、翻数据库、玩家查战绩都不用进游戏。**单服设计，不依赖任何第三方插件。**

---

### 一、环境要求

| 项 | 要求 | 说明 |
|---|---|---|
| 服务端 | Paper 1.21.1 | 需要 Paper 系（含 Purpur）；原版 Spigot 未验证 |
| Java | 21 | 必须 |
| 其他插件 | 无 | 不依赖 Vault / PlaceholderAPI / ProtocolLib |
| 数据库 | SQLite（内置）或 MySQL 5.7+ | 默认 SQLite，零配置 |

jar 内已 shade `sqlite-jdbc` 与 `mysql-connector-j`，服务器端不需要额外下载驱动。
`Adventure`（MiniMessage）与 `snakeyaml` 由 Paper 自带，不重复打包。

---

### 二、下载与安装

1. 下载本页附件 `LiteBrawl-1.0.1-Release.jar`
2. 放进服务器的 `plugins/` 目录
3. 重启服务器
4. 打开 `plugins/LiteBrawl/config.yml` 按需修改，执行 `/litebrawl reload`

**首次启动会自动完成这些事：**

- 生成 `config.yml`（每一段都有中文注释）、`messages.yml`、`快速上手.txt`
- 生成 `web.token`，在控制台打印网页控制台地址，并尝试自动打开浏览器
- 建好 SQLite 数据库 `plugins/LiteBrawl/litebrawl.db` 与表结构

**升级提示**：Paper 会把插件 remap 后缓存到 `plugins/.paper-remapped/`。
如果新 jar 用的是**同一个文件名**，服务端可能直接复用旧缓存（日志里不会再出现
`Remapping plugin ...`），表现是「换了 jar 但行为没变」。要么改文件名，要么先停服删掉
`plugins/.paper-remapped/<插件名>-<版本>.jar`。

---

### 三、开图三步

地图必须是服务器目录里**真实存在的世界文件夹**，插件不会凭空生成地形。

| 步骤 | 命令 | 说明 |
|---|---|---|
| 1 | `/maps create arena1 第一竞技场` | 目录名 `arena1`，显示名「第一竞技场」 |
| 2 | `/map setspawn` | 站到出生点，把脚下设为出生点 |
| 3 | `/map scan` | 扫描地图里**已有**的绿宝石块作为随机出生点 |

`/map scan` **不会放置任何方块**，它只读取。扫描中心是出生点，范围 `spawn.scan-radius`
（默认 160 格），高度默认覆盖 -64 ~ 320，所以天空图、洞穴图也能扫到。地图更大时临时加大半径：

```
/map scan 400
```

结果缓存在 `maps.yml`，控制台会打印进度。之后玩家进服会拿到大厅物品，
右键 8 号槽的下界之星即可进入战场。

---

### 四、玩法机制

#### 出生与入场

- 进服自动发放「开始游戏」物品，右键它或打 `/start` 进场
- 从扫描到的出生点里**随机**取一个，传送到方块上方 `spawn.y-offset`（默认 2 格）
- 装备、食物、箭全部在进场时自动发放

#### 初始装备

默认配置（`kit` 段，可改）：

| 部位 / 物品 | 默认值 |
|---|---|
| 头盔 | `NONE`（不戴） |
| 胸甲 / 护腿 / 靴子 | 铁质 |
| 剑 | 铁剑（无附魔） |
| 弓 | 普通弓 + **力量 I** |
| 箭 | 4 支 |
| 食物 | 64 熟牛排 |
| 耐久 | 全部不可损坏（`unbreakable: true`） |

#### 箭袋

- 箭是**真实物品**，射出后按玩家单独计时，每 5 秒补回一支
- 上限 4 支；商店「箭袋扩容」最多再 +2（`kit.max-arrow-bonus`），**死亡后失效**
- 满袋时禁止拾取地上的箭，避免刷箭
- 落地箭矢 3 秒后自动清除（`combat.arrow-ground-seconds`）

#### 即死方块

- 默认踩到竹马赛克死亡，包含 `BAMBOO_MOSAIC_SLAB` / `BAMBOO_MOSAIC_STAIRS` 变体
- 每 0.25 秒轮询脚下与脚部方块，**站桩不动也会判定**
- 创造模式会被强制切回生存再判定，不能用创造模式躲
- 对陪练假人同样生效（`spawn.lethal-affects-bots`）
- 免疫需要单独的 `litebrawl.bypass.lethal` 权限（默认没人有）

#### 世界规则

| 规则 | 默认 | 可配置项 |
|---|---|---|
| 破坏 / 放置方块 | 禁止 | `rules.allow-build` |
| 液体流动、火焰蔓延 | 禁止 | `rules.allow-liquid-flow` |
| 岩浆 / 火焰伤害 | 免伤 | `rules.lava-damage` |
| 除玩家外生物生成 | 禁止 | `rules.mob-spawn` |
| 存档里的旧怪 | 启动时清理 + 每 10 秒兜底 | `rules.remove-existing-mobs` |
| 空玻璃瓶 | 自动没收 | `rules.confiscate-glass-bottles` |
| 掉落物品 | 禁止 | `rules.allow-item-drop` |
| 摔落伤害 | 开启 | `rules.fall-damage` |

#### 战斗手感

- `combat.no-attack-cooldown: true` 时进战场把攻击速度拉到 1024，**没有 1.9+ 的攻击间隔**，
  就是 1.8 的连点手感；回大厅自动还原
- 击退倍率可调（`combat.knockback-multiplier`，1.0 = 原版）
- 互相造成伤害后进入**战斗标记**（默认 15 秒），期间禁止 `/spawn`、回大厅、开商店
- 玩家之间可以互相伤害，但**队友之间免伤**（含箭矢）

#### 死亡与复活

- 死亡不扣硬币，只累加 `deaths`
- 重生回到地图出生点（不是随机点），需要重新点「开始」
- 进场后有 `protection.seconds`（默认 3 秒）免伤，保护期内也打不出伤害

---

### 五、经济与成长

#### 收益

| 行为 | 硬币 | 经验 | 其他 |
|---|---|---|---|
| 击杀 | +5 | +5 | +1 金苹果 |
| 助杀 | +2 | +2 | — |
| 死亡 | 0 | 0 | 不扣钱，只记 `deaths` |

助杀判定：8 秒内对目标造成 ≥ 4.0 点伤害，且不是最后一击的人。

#### 反刷分

短时间内反复击杀同一个对手，收益递减：`factor = 0.5^n`，最低保留 10%。

- 统计窗口默认 600 秒（10 分钟）
- 第 2 次 50%、第 3 次 25%、第 4 次 12.5%… 到 10% 为止

#### 连杀赏金

- 连杀达到 5 次（`bounty.min-killstreak`）开始被悬赏
- 第一次挂 20 硬币（`bounty.base`），之后每多杀一人再加 10（`bounty.per-kill`）
- 被击杀时**赏金全额转给击杀者**，连杀与赏金一起清零
- 上赏金、赏金被拿走时全服广播（文案可配）
- 存在内存里，重启清零——刻意不落库，避免悬赏变成长期负担
- 掉线不清空（防「重连躲悬赏」），但下线期间不能被击杀

#### 等级

- 升至下一级所需经验 = `base-exp × growth^(等级-1)`，默认 100 × 1.35^(n-1)，上限 50 级
- **等级不入库**，由累计经验纯函数换算，避免两处数值漂移
- 聊天前缀、头顶铭牌 `[Lv.n]`、Tab 都读同一个等级值

---

### 六、排行榜

#### 全息排行榜

- `/map bar set <kills|level|coins|deaths>` 在当前位置生成
- 用 TextDisplay + 隐形盔甲架实现，**左右键**分别切换时间维度
- 每 30 秒刷新（`boards.update-seconds`），最多 10 行
- 时间维度：日榜 / 周榜 / 月榜 / 年榜 / 总榜

#### 榜单面板

- `/board` 打开 GUI 面板，背包能精确区分左右键
- 聊天版：`/top <kills|level|coins|deaths>`

#### 周期数据

日 / 周 / 月 / 年榜的数据存在独立表 `litebrawl_profiles_period`，按 `period_key` 分区，
不会污染总榜数据。

---

### 七、社交与外观

#### 组队

- 大厅 7 号槽指南针右键打开队伍界面，或 `/team`
- 邀请制：`/team invite <玩家>`，对方收到可点击的 [点击接受]
- 上限 8 人（`team.max-size`），邀请 60 秒有效
- **队友之间互相免伤**（含箭矢）
- 队长退出自动转交给下一个人
- 队伍只存在内存里，重启清空

#### 复活保护

- 进场后默认 3 秒免伤
- `protection.block-dealing: true` 时保护期内也打不出伤害，防止贴脸输出
- 侧边栏可用 `%protection%` 显示剩余秒数

#### 外观（6 类）

| 类型 | 作用 | 默认外观 |
|---|---|---|
| `KILL_MESSAGE` | 击杀播报换成自己的文案 | 撕裂播报 |
| `DEATH_MESSAGE` | 阵亡播报换成自己的文案 | 灵魂播报 |
| `KILL_EFFECT` | 击杀时在死者位置放粒子 + 音效 | 不死图腾特效 |
| `CHAT_EFFECT` | 聊天名字前的专属前缀 | 金色聊天前缀 |
| `NAME_STYLE` | Tab / 聊天名字样式 | 金色名字、渐变名字 |
| `TITLE` | 名字后的 `[称号]` | 杀戮之王、富可敌国 |

- 全部在商店用硬币购买（40 ~ 120 硬币），买完自动装备
- `/cosmetic` 可切换或卸下，也可以在个人设置界面里点选
- 已购买的外观落在玩家数据的 `cosmetics` 列，**换服、重登都还在**
- 头顶铭牌只能显示队伍颜色（客户端限制），渐变只在 Tab 和聊天里生效

#### 名字与血量条

- 头顶铭牌格式：`[Lv.n]名字[称号]`，每 20 tick 刷新
- 血量条同时显示在头顶和 Tab 列表，`%full%` 是满格心、`%empty%` 是空心
- 聊天格式 `chat.format` 支持 `%team%%display%`，队伍标签自动拼接

---

### 八、运营工具

#### 多地图轮换

- 按 `/maps list` 的顺序循环，默认每 600 秒一次，提前 30 秒广播
- 换图时所有在线玩家回到新地图出生点并回到大厅状态，需要重新点「开始」，
  避免带着上一张图的装备被传送
- 注册少于 2 张图时自动不启用
- `/map next` 立刻切换

#### 地图票选

```yaml
rotation:
  mode: VOTE    # ORDER = 按顺序；VOTE = 切到票数最高的图
```

玩家 `/vote <地图id>` 投票，`/vote` 看票数。轮换时如果有票就切到得票最高的地图并清空票数。

#### 陪练假人

- 在线玩家少于 3 人时自动上线，人够了自动撤掉（`bots.auto`）
- 默认 4 个，一半「大师」一半「新手」（`master-percent`）
- **大师**：主动追人，攻击力 4.0；击杀 +2 硬币 +2 经验
- **新手**：不设目标、伤害被取消；击杀 +1 硬币 +1 经验
- 用带玩家皮肤的僵尸冒充，装备与真人一致
- 可静音（默认开）、被打死 5 秒后自动复活
- 手动控制：`/lb bot spawn [数量]` / `clear` / `count`

> 假人需要世界难度 ≥ easy。难度是 `peaceful` 时僵尸会被立刻清除，控制台会给出警告。

#### 功能 NPC

```
/lb npc set <shop|cosmetic|board>   # 在脚下创建
/lb npc skin <玩家名>               # 换最近 NPC 的皮肤
/lb npc name <显示名>               # 改名
/lb npc move / remove               # 移动 / 删除最近的
/lb npc list                        # 列出全部
```

持久化在 `npcs.yml`，重启自动重生。NPC 是隐形盔甲架 + 玩家头，右键打开对应界面。

#### 双倍加成

三种开启方式：

1. 手动：`/lb boost start <coins|exp|both> <秒> [倍率] [玩家,...]`
2. 定时：`/lb boost schedule add <HH:mm> <coins|exp|both> <秒> [倍率]`（每天循环）
3. 触发器：连杀达到 10 次、或在线人数达到阈值时自动开（`boost.triggers`）

`/lb boost info` 看剩余时间，`/lb boost stop` 手动关闭。

#### 大厅快捷栏

| 槽位 | 物品 | 作用 |
|---|---|---|
| 8 | 下界之星 | 开始游戏 |
| 7 | 指南针 | 组队界面 |
| 6 | 箱子 | 物品商店（仅大厅可用） |
| 5 | 绿宝石 | 外观商城 |
| 4 | 红石 | 返回大厅 / 跨服跳转 |
| 3 | 比较器 | 设置（记分板、Tab、战斗提示） |
| 2 | 命名牌 | 个人设置（物品栏排列、假人开关、外观切换） |

#### 商店

默认 14 件商品，价格按「一次击杀 = 5 硬币」定的：

| 道具 | 价格 | 说明 |
|---|---|---|
| 金苹果 ×1 | 5 | 回血 + 抗性 |
| 迅捷药水 | 8 | 速度 I · 20 秒 |
| 治疗药水 | 10 | 立即回 4 颗心 |
| 末影珍珠 ×1 | 15 | 位移 |
| 力量药水 | 18 | 力量 I · 8 秒 |
| 箭袋扩容 | 20 | 箭上限 +1，死亡后失效 |
| 金色聊天前缀 | 40 | 外观 |
| 灵魂播报 | 40 | 外观 |
| 金色名字 | 50 | 外观 |
| 撕裂播报 | 60 | 外观 |
| 富可敌国（称号） | 60 | 外观 |
| 不死图腾特效 | 80 | 外观 |
| 杀戮之王（称号） | 80 | 外观 |
| 渐变名字 | 120 | 外观 |

**「先下单、下场发放」**：大厅买的东西不进背包，等下次点「开始」时和装备一起发，
避免在大厅囤货、也避免买了立刻送人。

---

### 九、网页控制台

内置 HTTP 服务（JDK 自带 `com.sun.net.httpserver`，无第三方依赖），默认只监听 `127.0.0.1:8787`。

#### 管理端

地址：`http://127.0.0.1:8787/?token=<web.token>`（首次启动自动生成 token 并打印）

| 功能 | 说明 |
|---|---|
| 开服向导 | 5 步填完就能开玩，每步都能随时回来改 |
| 表单分区 | 约 60 个常用配置项，不用手写 YAML |
| YAML 编辑器 | 行号、语法高亮、搜索、大纲、多文件切换 |
| 多文件编辑 | `config.yml` / `messages.yml` / `maps.yml` / `boards.yml` / `boost.yml` / `npcs.yml` |
| 保存保护 | 保存前先校验 YAML，写坏不会覆盖；保存后自动触发对应重载 |
| 自动保存 | 勾上后停手 1.2 秒自动写盘 |
| 数据库浏览 | 按击杀 / 硬币 / 经验 / 死亡 / 助杀翻排行（**列名白名单，不接受任意 SQL**） |
| 实时仪表盘 | 在线人数、当前地图、假人数、TPS、生效中的加成 |

所有 `/api/*` 都要 token。要外网访问就把 `web.bind` 改成 `0.0.0.0`，并自己做好防火墙。

#### 玩家面板

1. 玩家在游戏里打 `/link`，拿到 6 位绑定码（5 分钟有效）
2. 打开 `http://<服务器>:8787/me` 输码
3. 换到 12 小时有效的玩家 token，之后可以查自己的战绩、装备或卸下已拥有的外观

管理员可以用 `/litebrawl link <玩家名>` 替玩家代发码（**玩家不在线也行**），
适合「玩家说绑不上」的排查场景。

> 玩家 token 与管理端 token 是两套东西：玩家只能读自己的数据、只能动自己的外观，
> 碰不到服务器配置和数据库。

---

### 十、热更新

`plugins/LiteBrawl/HotFix/*.hotfix`（本质是 zip）可以在**不重启**的情况下改变行为。
本版本是 v2 格式：

```yaml
id: balance-tweak
api: 2
description: 平衡性调整
enabled: true
requires: "1.4"              # 主版本不匹配就拒绝加载
load-after: [other-id]       # 依赖：这些热更新必须先加载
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
| `/lb hotfix info <id>` | 详情：来源文件、加载时间、每一条覆盖的键值 |
| `/lb hotfix check <文件名>` | **只校验不加载**：api / requires / rules / actions |
| `/lb hotfix reload <id>` | 卸载后重新加载（改完文件不用重启） |
| `/lb hotfix reloadall` | 重新加载全部 |
| `/lb hotfix export <id>` | 把当前覆盖导出成新 `.hotfix`（固化调好的数值） |
| `/lb hotfix unload <id>` | 卸载并**还原被覆盖的配置** |

支持的动作：`console:<命令>`、`broadcast:<文本>`、`title:<主>|<副>`、`sound:<音效名>`。

**能力边界（JVM 限制，不是实现取巧）**

- 能：热改配置、执行命令与广播、热加载**新类名**的模块（可直接调插件和 Bukkit API）
- 不能：替换已经加载过的类（比如改 `GameService` 的逻辑），那种必须重启

---

### 十一、命令速查

#### 玩家

| 命令 | 别名 | 说明 |
|---|---|---|
| `/start` | | 进入战场 |
| `/shop` | | 打开商店（仅大厅） |
| `/stats [玩家]` | | 查看战绩 |
| `/top <kills\|level\|coins\|deaths>` | `/leaderboard` | 聊天版排行榜 |
| `/board` | `/boards`、`/rank` | 排行榜面板，左右键切换 |
| `/sb` | | 开关侧边栏 |
| `/team [create\|accept\|leave\|invite <玩家>]` | | 不带参数打开组队界面 |
| `/cosmetic [list\|equip <id>\|off <类型>]` | `/cos` | 管理已购买外观 |
| `/spawn` | | 返回出生点（战斗中不可用） |
| `/vote [地图id]` | `/mapvote` | 给下一张地图投票 |
| `/play [服务器名]` | `/hub` | 通过代理跳服 |
| `/link` | `/bind` | 生成网页绑定码 |

#### 管理员（`litebrawl.admin`，默认 op）

| 命令 | 说明 |
|---|---|
| `/maps create <目录名> <显示名>` | 把世界注册为地图 |
| `/maps list` / `select <id>` / `delete <id>` | 列出 / 切换 / 删除注册（**不删世界文件**） |
| `/map setspawn` / `scan [半径]` / `info` | 出生点与扫描 |
| `/map bar set\|remove\|list <榜单>` | 全息排行榜 |
| `/map next` | 立刻切图 |
| `/litebrawl reload` | 重载配置 |
| `/litebrawl coins\|exp give\|take\|set <玩家> <数量>` | 调整经济 |
| `/litebrawl status` | 一次性看清服务端状态（排查用） |
| `/litebrawl link <玩家名>` | 代发网页绑定码 |
| `/litebrawl bot spawn\|clear\|count` | 手动控制假人 |
| `/litebrawl npc ...` | 功能 NPC |
| `/litebrawl boost ...` | 双倍加成 |
| `/litebrawl hotfix ...` | 热更新 |

---

### 十二、配置索引

`config.yml` 每一项都有中文注释，这里只列段落用途：

| 段落 | 内容 |
|---|---|
| `prefix` | 全局消息前缀 |
| `start-item` | 大厅「开始游戏」物品 |
| `kit` / `kit-layouts` | 初始装备与三种物品栏排列 |
| `spawn` | 出生方块、即死方块、扫描范围 |
| `rules` | 破坏 / 放置 / 流动 / 岩浆 / 刷怪 / 瓶子 / 摔落 |
| `rewards` | 击杀与助杀奖励、助杀窗口 |
| `bounty` | 连杀赏金 |
| `rotation` | 地图轮换与票选 |
| `level` / `display` | 等级曲线、铭牌与血量条 |
| `chat` | 聊天格式 |
| `shop` | 商店标题、行数、商品 |
| `cosmetics` | 8 个默认外观定义 |
| `boards` | 全息榜刷新频率与格式 |
| `scoreboard` / `tab` | 侧边栏与 Tab 列表 |
| `combat` | 攻击速度、击退、战斗标记 |
| `team` | 组队上限与界面 |
| `lobby-items` | 大厅快捷栏 7 个槽位 |
| `protection` | 复活保护 |
| `anti-farm` | 反刷分 |
| `boost` | 双倍加成与触发器 |
| `bots` | 陪练假人 |
| `hotfix` | 自动加载热更新 |
| `web` | 网页控制台 |
| `storage` | SQLite / MySQL |
| `proxy` | 跨服跳转 |

`messages.yml` 单独存放击杀 / 死亡 / 连杀播报文案和武器名，改完 `/litebrawl reload` 生效。

---

### 十三、数据存储

```yaml
storage:
  type: SQLITE              # 或 MYSQL
  save-interval-seconds: 300
```

**切换存储类型需要重启**，`/litebrawl reload` 不会重建连接。

表结构（表名可配，默认 `litebrawl_profiles`）：

```sql
uuid        VARCHAR(36) PRIMARY KEY,
name        VARCHAR(32),
coins       BIGINT,
experience  BIGINT,
kills       INT,
deaths      INT,
assists     INT,
updated_at  BIGINT,
cosmetics   VARCHAR(512) NOT NULL DEFAULT '',
settings    VARCHAR(512) NOT NULL DEFAULT ''
```

周期榜另用一张 `litebrawl_profiles_period` 表，字段为 `uuid / name / period_key / kills / deaths`。

---

### 十四、安装后自检清单

装完按这个走一遍，能发现 90% 的配置问题：

| 检查 | 命令 / 操作 | 期望结果 |
|---|---|---|
| 插件是否正常加载 | `/litebrawl status` | 打印版本、存储路径、地图数、在线数、TPS |
| 地图是否注册 | `/maps list` | 至少一张，且当前地图有显示 |
| 出生点是否有效 | `/map info` | 「出生方块」数量 > 0；为 0 就重新 `/map scan` |
| 大厅物品是否发放 | 玩家进服 | 8 号槽有下界之星 |
| 进场是否正常 | 右键下界之星 | 传送到绿宝石块上方，装备齐全 |
| 商店是否可开 | 大厅 `/shop` | 14 件商品，点一个能扣钱 |
| 网页控制台 | 浏览器打开控制台打印的地址 | 能看到向导和状态面板 |
| 假人是否出现 | 人数不足时观察 | 能看到僵尸假人；没有就查世界难度 |

---

### 十五、常见问题

**Q：出生点一直是 0，进不去战场？**
地图里没有绿宝石块。插件**不会**替你放方块，需要你自己在地图里铺好 `EMERALD_BLOCK`，
然后 `/map scan`。天空图记得确认 `spawn.scan-y-min` / `scan-y-max` 覆盖到。

**Q：假人看不见，或者一出来就消失？**
世界难度是 `peaceful`。僵尸会被立刻清除。把 `server.properties` 的 `difficulty` 改成 `easy`
或更高，重启服务端。控制台对这种情况有明确警告。

**Q：换了新 jar，但行为没变化？**
Paper 的 remap 缓存。停服删掉 `plugins/.paper-remapped/<插件名>-<版本>.jar`，
或者直接给新 jar 改个文件名。

**Q：商店买的东西没进背包？**
设计如此——「先下单、下场发放」。下次点「开始」进场时和装备一起发。

**Q：网页打不开 / 提示 token 无效？**
默认只监听 `127.0.0.1`，只能从本机访问；地址里的 token 要和
`plugins/LiteBrawl/config.yml` 的 `web.token` 一致（或 `web.token` 文件）。改端口后记得重启。

**Q：玩家 `/link` 拿不到码？**
先确认 `web.enabled: true`。管理员可以用 `/litebrawl link <玩家名>` 代发。

**Q：头顶名字能做渐变色吗？**
不能。客户端只接受队伍单一颜色。渐变样式只作用于 Tab 和聊天。

**Q：改了配置没生效？**
大部分键 `/litebrawl reload` 即可；`storage.type` 必须重启服务器。

---

### 十六、已知限制

- `/map scan` 是主线程分帧扫描（每 tick 3 个 chunk），半径开很大时会占用 tick 时间，
  建议单次不超过 300
- 方块保护对所有人生效，运维建造请用 `litebrawl.bypass.build`；
  **这个权限不会**让你免疫即死方块，免疫要单独给 `litebrawl.bypass.lethal`
- 头顶铭牌无法渐变（客户端限制）
- 热更新不能替换已加载的类
- 组队、赏金、票数存在内存里，重启清空（玩家数据与外观不受影响）
- 跨服只实现了 Bungee 插件消息通道，Velocity 需要开 `bungee-plugin-message-channel`

---

### 十七、许可

[MIT License](https://github.com/DengzaDev/LiteBrawl/blob/main/LICENSE)。

完整文档见 [README](https://github.com/DengzaDev/LiteBrawl#readme)。
