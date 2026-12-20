# 本地与 `origin/main` 版本差异说明

| 项目 | 内容 |
|---|---|
| 仓库 | `D:\A-Code\LiteBrawl`（`https://github.com/DengzaDev/LiteBrawl.git`） |
| 对比基线 | `origin/main` = `dff4c24ecc042b5e47cb729376bff0d8b812160b`（2026-12-06 17:10 +0800，「移除误提交的审查用 worktree，并加入忽略规则」） |
| 本地 HEAD | `dff4c24ecc042b5e47cb729376bff0d8b812160b`，分支 `main`，upstream = `origin/main` |
| 取证方式 | 只读：`git fetch origin --prune`、`git status`、`git branch -vv`、`git rev-list --left-right --count`、`git diff --stat`、`git show --stat`、`git merge-base --is-ancestor`、源码抽查 |
| 取证时间 | 2026-12-06 17:2x |

---

## 1. 一句话结论

**本地与 GitHub 上的 `origin/main` 完全一致，既没落后也没领先：同一个 commit `dff4c24`，`0 / 0` 个 commit 差，产品代码零文件差，工作区与暂存区都干净。** 唯一多出来的东西是未跟踪的审计报告 `AUDIT-REPORT.md` 和一个被忽略的审计工作树 —— 都不是代码差异。上一轮审计之后，本地没有再发生任何改动，所以"本地和远程差了什么"的答案是：**什么都没差**。

---

## 2. 实测数据

| 检查项 | 命令 | 结果 |
|---|---|---|
| 当前分支 / upstream | `git status -b` | `## main...origin/main`（无 ahead/behind 标记） |
| 分支与跟踪 | `git branch -vv` | `* main dff4c24 [origin/main] 移除误提交的审查用 worktree，并加入忽略规则` |
| HEAD | `git log -1` | `dff4c24ecc042b5e47cb729376bff0d8b812160b` |
| 远程引用刷新 | `git fetch origin --prune` | 无新引用；`origin/main` 仍为 `dff4c24` |
| commit 差 | `git rev-list --left-right --count origin/main...HEAD` | `0	0`（左：远程独有 0；右：本地独有 0） |
| 三路差异 | `git diff --stat origin/main...HEAD` | 空输出 |
| 工作区改动 | `git diff --stat` | 空输出 |
| 暂存区改动 | `git diff --cached --stat` | 空输出 |
| 未跟踪文件 | `git status --porcelain` | 仅 `?? AUDIT-REPORT.md` |
| merge-base | 由 `0 0` 与 `merge-base --is-ancestor` 推定 | `merge-base(origin/main, HEAD) = dff4c24`，即 HEAD 本身 |
| 远程分支 | `git ls-remote --heads origin` | 只有 `refs/heads/main` = `dff4c24` |
| 本地标签 | `git tag -l` | `v1.0.1`、`v1.0.2`、`v1.0.3`、`v1.0.4` |
| stash | `git stash list` | 空 |

**关系判定：完全同步（up to date）。不是落后，不是领先，也不是分叉。** 因为 `merge-base` 就等于双方 HEAD，三方合并没有冲突的可能。

---

## 3. 三类差异清单

### 3.1 本地独有

| 类别 | 路径 | 说明 |
|---|---|---|
| 产品代码 | — | **无。** 本地没有任何未提交的改动，也没有任何未推送的 commit |
| 非产品（未跟踪） | `AUDIT-REPORT.md`（47 258 字节，生成于 2026-12-06 17:18） | 上一轮只读审计的产出报告，不是产品代码，未入库，也未混进代码差异 |
| 非产品（被忽略） | `.worktrees/audit-origin-main/` | 审计时用的 `git worktree`，detached HEAD 固定在 `dff4c24`。已被 `.gitignore` 的 `.worktrees/` 规则忽略，`git status` 不显示 |
| 非产品（被忽略） | `test-server.zip`（422 MB）、`test-server/`、`target/` | 本机测试服打包、测试服目录、Maven 构建产物；均在 `.gitignore` 中，不属于版本差异 |

### 3.2 远程独有

| 类别 | 路径 | 说明 |
|---|---|---|
| 产品代码 | — | **无。** `origin/main` 上不存在本地没有的 commit 或文件 |
| 分支 | — | 远程只有一个 `main`，没有其它可对比的分支 |

### 3.3 双方都改过（潜在冲突点）

| 文件 | 冲突风险 |
|---|---|
| — | **无。** 因为 `merge-base = dff4c24 = 双方 HEAD`，双方没有各自前进的提交，任何文件都不存在"两侧各改一版"的情形；将来 `pull` 会是 fast-forward 或无操作，不会产生冲突 |

> 结论：三类清单里，产品代码两栏都是空的。任何"本地和远程功能不一样"的直觉，都来自审计报告里列出的**已存在于当前代码中的缺陷**，而不是版本差异 —— 见第 5 节。

---

## 4. 重点核对：两个远程提交的修复是否已在本地

`git merge-base --is-ancestor` 逐个验证，三个提交都是本地 HEAD 的祖先：

```
dcff0eb ancestor-of-HEAD: True (exit=0)
1f1e166 ancestor-of-HEAD: True (exit=0)
dff4c24 ancestor-of-HEAD: True (exit=0)
```

即本地历史链是 `dcff0eb`（1.0.4 发布）→ `1f1e166`（安全修复）→ `dff4c24`（清理 worktree），本地 HEAD 就在链尾。**两个提交的修复全部已在本地，不存在"远程修好了、本地还带着漏洞"的情况。**

对 `1f1e166` 的每一项做了源码抽查（行号对应当前 `dff4c24` 工作树）：

| 修复项 | 落点 | 本地状态 | 证据 |
|---|---|---|---|
| 网页鉴权 fail-open | `src/main/java/com/litebrawl/web/WebConfigServer.java:956` | 已修 | `authorized()` 在 `web.token` 为空时直接 `return false` 并打 warning（原来 `return true`，而模板默认 token 为空 = 后台对任何人敞开） |
| CSRF / 跨站状态变更 | `src/main/java/com/litebrawl/web/WebConfigServer.java:1023` | 已修 | `requirePost()` 校验 `Sec-Fetch-Site` 与 `Origin`，非本机来源回 403；`/api/set`、`/api/save`、`/api/action` 等入口前置调用 |
| 绑定码暴力破解 | `src/main/java/com/litebrawl/web/WebConfigServer.java:766` | 已修 | 按 IP 的 5 分钟滑窗，超 `LINK_MAX_TRIES` 回 429；绑定码一次性消费（`linkCodes.remove`） |
| 热更新路径穿越 | `src/main/java/com/litebrawl/hotfix/HotfixLoader.java:765` | 已修 | `resolveInFolder()` 拒绝含分隔符 / `..` / `:` 的文件名并校验规范化后仍在目录内；`resolveSafe()`（:290）挡 ZIP Slip；解压时 id 净化（:455-459） |
| token 泄露 | `src/main/java/com/litebrawl/LiteBrawlPlugin.java:233`、`WebConfigServer.java:237/413` | 已修 | 日志改用不带 token 的 `baseUrl()`；`/api/config` 对 password/token/secret 回显 `***`，保存时用原值还原 |
| 请求体超时 | `src/main/java/com/litebrawl/web/WebConfigServer.java:293` | 已修 | `BODY_TIMEOUT_NANOS = 10s`，`readBody()` 带 deadline 与 `MAX_BODY_BYTES = 1 MB`，慢连接不再能占死线程 |
| 赏金刷币 | `src/main/java/com/litebrawl/game/GameService.java:150/226` | 已修 | 自杀时 `killer = null`；赏金同样乘 `antiFarm` 的 `farmFactor`，堵住 A/B 互挂赏金循环 |

同一提交里还有两项不在提交标题内的加固，本地也都在：

| 修复项 | 落点 | 说明 |
|---|---|---|
| 硬币/经验溢出清零 | `src/main/java/com/litebrawl/data/Profile.java:157` | `safeAdd()` 溢出时饱和到 `Long.MAX_VALUE`，不再因 `Math.max(0, x)` 把巨额余额清零 |
| `/play` 绕过代理白名单 | `src/main/java/com/litebrawl/proxy/ProxyService.java:57` | 目标服务器必须在 `proxy.servers` 白名单内，且名字需匹配 `[a-z0-9_-]{1,32}`，同时避免把玩家输入拼进 MiniMessage |

`dff4c24` 只改了两处：`.gitignore` 增加 `.worktrees/` 规则，并从索引中删除误提交的 `.worktrees/audit-origin-main` 指针文件。本地 HEAD 就是它，因此 `.worktrees/` 现在被正确忽略 —— 这也是为什么它不出现在 `git status` 里。

---

## 5. 这对你意味着什么

**1）不需要 `git pull`。** 本地就是最新版，拉取不会有任何内容变化。

**2）不需要"先提交再拉"。** 没有待提交的改动，也没有未推送的 commit；工作区和索引都是干净的。

**3）安全修复全在本地，不用为此担心。** 网页后台 fail-open、CSRF、绑定码爆破、热更新穿越、token 泄露、请求体超时、赏金刷币、`/play` 白名单绕过、硬币溢出 —— 这九项在本地代码里逐条能查到实现，不是只写在 commit message 里。

**4）审计报告里的问题不会因为"对比版本"而消失。** `AUDIT-REPORT.md` 的审计基线本身就是 `dff4c24`，报告开头也写明了 `dcff0eb → 1f1e166 → dff4c24` 的前进过程，并把已修项移入附录。报告里的 6 条漏洞（V1-V6）与 14 条缺陷（D1-D14）是**当前这份代码仍然存在的设计问题**，与本地/远程同步与否无关。要处理它们只能改代码，不能靠拉取。

**5）两件收尾小事（都不影响代码）：**
- `AUDIT-REPORT.md` 目前是未跟踪文件。要么提交进仓库（建议移到 `docs/` 并加一句生成方式），要么加进 `.gitignore`，二选一，别让它一直躺在 `git status` 里。
- `.worktrees/audit-origin-main` 是审计用的独立工作树，已随 `dff4c24` 被忽略。确认不再需要时可用 `git worktree remove .worktrees/audit-origin-main` 清掉，释放磁盘；在此之前它对主工作区没有任何影响。

**6）不要提交的内容：** `test-server.zip`（422 MB，含服务端 jar、第三方插件、世界存档、`litebrawl.db`、带真实 `web.token` 的 `config.yml`）已在 `.gitignore` 中，别用 `-f` 强推。

---

## 6. 同类插件对照与可加功能

> 这一节回答"查询同类插件，看还能加点什么"。同类的公开资料来自 SpigotMC / Voxel / 项目 wiki 的插件页；LiteBrawl 现有能力来自本仓库 `plugin.yml`、`RootCommand` 与 `src/main/java/com/litebrawl/**` 的实际代码。**只列当前没有的，不重复现有功能。**

### 6.1 查到的同类插件

| 插件 | 定位 | 值得借鉴的能力 |
|---|---|---|
| **EasyFFA**（Voxel） | 现代 FFA，强调运维效率与玩家流 | 两点选区式 safe zone 编辑器、带倒计时的地图轮换、按地图绑定 kit、等级阶梯、连杀播报、多级赏金、combat logging 标记与惩罚、公开事件 API（`GameStartEvent` / `KillstreakChangeEvent` / `PlayerRankUpEvent`） |
| **BuildFFA**（SpigotMC） | 可建造的 FFA | 多竞技场 + 轮换、自定义 kit、排行榜、聊天反刷屏、方块转换 |
| **PremiumPvP**（SpigotMC） | KitPvP 全家桶 | `/duel` 1v1、公会、补给空投（supplydrop）、箱子（crates）、个人/全服 booster、可点击排行榜牌子、`/report` |
| **BedWars1058** | 成熟 minigame 框架 | PlaceholderAPI 全套占位符（`%bw1058_stats_kills%` 等）、带 Web 界面的统计、内置 party、LeaderHeads 支持、面向开发者的 API |
| **FFA kits**（Modrinth） | 轻量 kit 系统 | 每个 kit 独立权限与冷却、`kits.yml` 全配置、GUI 布局可调 |

### 6.2 LiteBrawl 已经有的（不要重复建议）

地图轮换与 `/vote` 投票、`/board` 全息排行榜与日/周/月/年/总榜、组队免伤、6 类外观与称号、赏金与 `0.5^n` 反刷分、等级换算、商店、陪练假人、功能 NPC、侧边栏/Tab、`/lb build` 建造模式、昼夜与天气、热更新（`hotfix.yml` + ZIP）、网页控制台与 `/link` 绑定、跨服 `/play`、备份、SQLite/MySQL。

### 6.3 建议加的功能（按投入产出排序）

| 优先级 | 功能 | 为什么值得做 | 实现落点（现状） |
|---|---|---|---|
| **高** | **PlaceholderAPI expansion** | 服务器/计分板/称号插件生态的事实标准；BedWars1058 靠它接入了所有外部展示位。`pom.xml` 目前无 PAPI 依赖，`plugin.yml` 无 `softdepend`，等于这块完全空缺 | 新增 `placeholder/LiteBrawlExpansion`，`plugin.yml` 加 `softdepend: [PlaceholderAPI]`，暴露 coins/level/kills/deaths/kdr/streak/bounty |
| **高** | **公开 API + 自定义事件** | 让服主能写附属插件（赛季奖励、Discord 播报），也是所有成熟 minigame 的分水岭；EasyFFA 明确提供 `GameStartEvent` 等四类事件 | 现在所有服务都是 `final class` + 包内直连，`GameService` 里可直接 `Bukkit.getPluginManager().callEvent(...)` |
| **中** | **观战与死亡回放** | 当前死亡即回大厅，玩家没有"看别人怎么打"的路径；这是 FFA 留存的关键体验 | `GameService` 死亡分支（:184-193）已有完整上下文，可加 spectator 状态 + 固定机位 |
| **中** | **每日任务 / 成就** | BedWars1058 早期把 Quests/Challenges/Achievements 列为待补项，说明这是公认缺口；对"玩得久不会变强"的 FFA 尤其重要 | `Profile` 已有按日聚合的 `recordKill/recordDeath`，扩展成任务进度即可 |
| **中** | **补给空投事件** | 给对局制造中期节奏点，PremiumPvP 的 supplydrop 就是干这个；实现成本低（定时在随机绿宝石点生成带箱子的空投） | `MapService` 已有出生点列表，`RotationService` 有调度器可复用 |
| **低** | **排位 / ELO 与赛季** | 给硬核玩家长期目标；BedWars1058-Ranked 用 Elo + 段位证明可行 | 需要新增表与匹配，工作量大，建议放在 API 之后 |
| **低** | **安全区可视化编辑器** | 现有 `ProtectionService` 是全局规则，改区域要改配置；EasyFFA 的两点选区更友好 | `RootCommand` 已有 `/map` 子命令骨架，加 `/lb zone pos1|pos2` |
| **低** | **战斗日志惩罚** | 现有 `CombatTagService` 只做"战斗中禁止回大厅"，没有断线惩罚；EasyFFA 把 tag + 惩罚做成一套 | `CombatTagService` 加 `PlayerQuitEvent` 分支 |

> 取舍建议：先做 **PAPI + 事件 API** 这两件"接生态"的事，它们不改玩法、风险低、收益面最大；观战和每日任务属于体验型增量，适合作为 1.1 的玩法更新。

---

## 7. 取证命令清单（可复现）

```powershell
cd d:\a-code\litebrawl
git remote -v
git status --porcelain=v1 -b
git branch -vv
git log -1 --format='%H %ci %s'
git fetch origin --prune
git rev-parse origin/main HEAD
git rev-list --left-right --count origin/main...HEAD
git log --oneline --graph --left-right origin/main...HEAD
git diff --stat origin/main...HEAD
git diff --stat ; git diff --cached --stat
git stash list
git tag -l
git ls-remote --heads origin
git worktree list
git merge-base --is-ancestor dcff0eb HEAD ; git merge-base --is-ancestor 1f1e166 HEAD
git show --stat 1f1e166 ; git show --stat dff4c24
```

全部为只读命令；`git fetch` 只更新远程跟踪引用，未改动工作区、索引、分支或历史。**未执行** `merge`、`pull`、`checkout`、`reset`、`stash`、`commit`、`push`。

---

## 8. 拿不到 / 未验证的信息

- **远程只有 `main` 一个分支**（`git ls-remote --heads` 已确认），没有其它分支可对比；如果 GitHub 侧存在私有分支或未推送的本地分支，本机看不到。
- **GitHub Releases 附件与本地 `test-server.zip` 是否同一份**：未下载远程附件做哈希对比，无法确认。本地该文件 422 MB 且被忽略，仅作本机测试用途。
- **远程 issue / PR / Actions 运行结果**：本轮只对比 git 历史，未查询 GitHub API，因此不评价 CI 状态。
- **构建与测试是否通过**：本轮是版本差异核对，未执行 `mvn` 构建或 JUnit；如需验证请另行运行。

---

## 9. 本次写入的文件

| 路径 | 性质 |
|---|---|
| `docs/version-diff.md` | 本文件，新增（本任务要求的交付物）。除此之外**未修改任何已跟踪文件**，`git status` 除 `AUDIT-REPORT.md` 与本文件外应为干净 |
