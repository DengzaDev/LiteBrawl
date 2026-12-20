# LiteBrawl 热更新恢复：机制设计与安全规格

> 面向 1.1.1 的设计文档（只做设计，不含实现代码）。
> 原始实现的全部事实来自 `794ae03`（移除热更新）的**父提交** `794ae03^`，逐文件取回核对，不靠印象重写。
> 实现基线：1.1.0（`release/1.1.0` = `d23b322`）+ i18n 合并产物（`release/1.1.0-i18n` = `f755520`）。
> 本文写于 2026-12-06；实现还没开始，文中所有行号引用的是**当前基线**的行号。

---

## 0. 结论摘要

| 项 | 结论 |
| --- | --- |
| 推荐机制形态 | 沿用 `.hotfix`（zip）+ `hotfix.yml` manifest 的打包形态与 `HotfixModule` 接口，但把「代码能力」与「声明式能力」拆成两级权限：**声明式**（配置覆盖 + 通知动作）与**代码**（`.class` 模块） |
| 关键安全改造 | ① Ed25519 验签（零新依赖，JDK 21 原生）；② `console:` 动作收敛到 5 条白名单命令；③ `cmd-as:` 默认取消；④ 规则覆盖限定键前缀，`web.`/`storage.`/`hotfix.` 永远禁改；⑤ 自动加载默认关闭 |
| 推荐档位 | **收敛档（balanced）**：签名必填 + 代码补丁允许 + 动作面白名单 + 默认关闭自动加载 |
| 工作量 | 新增生产代码 ≈ 1060–1300 行（6 个类）、新增测试 ≈ 700–860 行（5 个测试类 / 54 个用例）、工具 ≈ 150–200 行、修改 ≈ 500–700 行（10 个源文件 + 5 份文档）；合计 ≈ 2000–2500 行，**3–5 人日** |
| 最大风险 | 签名摘要「插件算出来的」与「签名工具算出来的」不是同一个字节序列 → 用**单一实现**（插件里一个 public 静态方法，签名工具直接调它）+ 固定向量测试锁死 |
| 干净回退 | 机制默认关闭（`hotfix.enabled: false`），服主不配就是「1.1.0 的行为」；真要彻底删，代码是纯新增，回退等于反向做一次 `794ae03` |

---

## 1. 原始实现核对（事实基线）

从 `794ae03^` 取回，原始实现长这样（下面每条都有出处）：

| 事实 | 出处 |
| --- | --- |
| 补丁目录固定 `<数据目录>/HotFix/`，只认直属目录的 `*.hotfix`（zip/jar） | `HotfixLoader.java` 的 `folder()` / `resolveInFolder()` |
| manifest 是包内根目录的 `hotfix.yml`，格式版本 `api: 1..2` | `HotfixLoader.apply()` 的 `API_VERSION = 2` |
| manifest 字段：`id` `api` `description` `enabled` `requires` `load-after` `rules` `actions` `module` `auto-disable-after` | 同上 |
| `rules` 覆盖的是**内存里的 config**（`plugin.getConfig().set`），支持 `+N` / `-N` 增量、`remove` 删除、键名带 `+`/`-` 表示列表追加/移除 | `applyRuntimeOverrides()` + `resolveRuleValue()` + `mergeList()` |
| `actions` 支持 `console:` `broadcast:` `title:` `sound:` `msg:` `actionbar:` `cmd-as:` `delay:` | `runAction()` |
| `module:` 声明的类名从包里解压出的 `.class` 用 `URLClassLoader` 加载，必须实现 `HotfixModule`，且**只能是从未加载过的新类名** | `apply()` 里的 `Class.forName(moduleName, false, loader)` |
| 解压有 ZIP Slip 防护（`resolveSafe`）+ 上限（2000 个 class / 32 MB） | `extractClasses()` |
| 文件名解析已拒绝路径分隔符、`..`、盘符、非常规扩展名，且要求文件直属目录（`Files.isSameFile(path.getParent(), folder)`） | `resolveInFolder()` |
| 事务回滚：先备好模块再动配置；`module.enable()` 抛异常 → 回滚配置 + 关 ClassLoader | `apply()` 的 catch 分支 |
| **没有任何签名/校验**：`autoLoad()` 启动时把目录下所有 `*.hotfix` 按文件名排序逐个 `apply()` | `autoLoad()` |
| `console:` 直接 `Bukkit.dispatchCommand(Bukkit.getConsoleSender(), ...)`，**无白名单** | `runAction()` |
| `cmd-as:` 直接 `Bukkit.dispatchCommand(player, command)`，**不校验玩家权限等级** | `runAction()` |
| `HotfixModule` 接口签名 | `void enable(LiteBrawlPlugin plugin, FileConfiguration manifest) throws Exception;` + `default void disable() {}` |

被删掉的引用共 14 个文件（`git show 794ae03 --stat`），逐项核实后的落点：

| 文件 | 改动 | 1.1.1 要动吗 |
| --- | --- | --- |
| `hotfix/HotfixLoader.java` | 删除（848 行） | 重新实现（不复用原文，只复用接口与 manifest 语义） |
| `hotfix/HotfixModule.java` | 删除（18 行） | 原样恢复 |
| `test/.../HotfixPathTest.java` | 删除（89 行 / 6 用例） | 恢复 + 扩充 |
| `tools/hotfix-src/hotfix.yml` | 删除（示例） | 恢复并改写成新格式示例 |
| `LiteBrawlPlugin.java` | 删 `hotfixes` 字段与 `autoLoad()`；删 `applyRuntimeOverrides()`；加 `warnLegacyHotFixFolder()` | 改写 |
| `Settings.java` | 删 `hotfixAutoLoad()` 与字段 | 改写（换成新键快照） |
| `command/RootCommand.java` | `/lb hotfix` 从 9 个子命令砍成一行提示（`RootCommand.java:84` 分发、`:881-890` 提示桩） | 恢复子命令 |
| `web/WebConfigServer.java` | 删 state JSON 的 `"hotfixes"` 字段 | 加回 |
| `resources/web/index.html` | 删状态块里的「热更新」格子 | 加回 |
| `resources/config.yml` | `hotfix:` 段 → 3 行注释（基线 `:579-583`） | 改写成新配置段 |
| `resources/plugin.yml` | 描述去掉「热更新」；权限节点只剩 `litebrawl.admin` / 两个 bypass | 描述改回；加 `litebrawl.hotfix` |
| `.github/workflows/release.yml` | 删「打包热更新示例」步骤与 `target/*.hotfix` 附件 | 加回（示例包） |
| `.gitignore` | 删 `*.hotfix` | 加回 |
| `README.md` / `README.en.md` / `COMPAT.md` / `CONTRIBUTING.md` / `CHANGELOG.md` | 大量「本版本不支持热更新」表述 | 改写 |

---

## 2. 推荐的机制形态

### 2.1 结论

**沿用 `.hotfix` zip 包 + `hotfix.yml` manifest，把补丁能力拆成两级，权限分开管：**

- **L1 声明式补丁**：只含 `rules`（配置覆盖）与通知类 `actions`（`broadcast` / `title` / `sound` / `msg` / `actionbar` / `delay`）。**不执行任何第三方代码**，攻击面 ≈ 「改几个游戏数值 + 发几条消息」。
- **L2 代码补丁**：额外含 `module:` + `.class`。执行任意 Java 代码，攻击面 = 整服接管。**必须签名才允许加载**，且 Custom 版禁用。

理由：

1. **打包形态不用重新发明。** 原实现的 manifest（`api` / `requires` / `load-after` / `rules` / `actions` / `module` / `auto-disable-after`）语义清晰、已被服主熟悉，改格式等于让所有历史补丁作废。
2. **能力分级才能做安全档位。** 审计 V1 的要害是「无签名代码加载 + 任意控制台命令」这两件事捆在一起。把它们拆开，就能做出「允许改数值、不允许跑代码」的中间档，而不是只有「全开 / 全删」两个极端。
3. **执行类动作收敛后，声明式补丁本身可以留。** 一条 `say` 或一次赏金加成不构成整服接管；把 `console:` 收到白名单、把 `cmd-as:` 取消之后，L1 补丁的残余风险接近于「网页面板能改 config.yml」——而那本来就只需要 admin token。
4. **代码补丁不删。** 紧急修一个线上 bug 不能等重启，这才是热更新真正的存在理由。删掉它，热更新就退化成「带版本管理的 config 覆盖」，不如直接改 config.yml + `/lb reload`。

### 2.2 具体形态

**补丁包结构**（仍是 zip，`*.hotfix`）：

```
some-patch.hotfix            (zip)
├── hotfix.yml               必需，manifest
├── hotfix.sig               必需（strict/balanced 档），64 字节 Ed25519 签名或其 Base64
└── classes/                 可选，L2 代码补丁才带
    └── com/example/MyPatch.class
```

**manifest 字段**（沿用 v2，新增 2 个）：

```yaml
id: balance-tweak            # 补丁 id，卸载/重载按它定位
api: 2                       # 格式版本，沿用 v2
description: 示例补丁
enabled: true
requires: "1.1"              # 主版本号匹配才加载
load-after: [other-id]       # 依赖的其他补丁
kind: rules                  # 新增：rules（仅声明式） | code（含 .class 模块）
rules:                       # 覆盖 config.yml 的键（内存生效）
  bounty.base: "+15"
  kit.arrow-regen-seconds: 3
  spawn.lethal-blocks+: [ SLIME_BLOCK ]
actions:                     # 加载后执行一次
  - "broadcast:<gold>[热更新]</gold> <gray>平衡性调整已生效</gray>"
module: com.example.MyPatch  # 仅 kind: code 时可用
auto-disable-after: 3600     # 秒；到时自动 unload 并还原配置
```

`kind` 默认值规则：**包内存在 `.class` 条目 → 视为 `code`；否则视为 `rules`**。显式写 `kind` 时以显式值为准，但「声明 `kind: rules` 却带 `.class`」按违规处理（整包拒绝），避免用声明骗过检查。

### 2.3 被否掉的形态

| 被否形态 | 否掉的理由 |
| --- | --- |
| **直接放 `.class` / `.jar` 到插件目录，由插件扫描加载** | 没有 manifest 就没法做「签名覆盖哪部分内容」「能改哪些配置键」「动作面白名单」这三件事；扫描整个插件目录等于把「谁往 plugins/ 里丢文件」变成提权面（其它插件、备份还原、面板上传都可能丢文件） |
| **沿用原版 848 行 HotfixLoader 不动，只加一个签名** | 原版 `runAction()` 里 `console:` / `cmd-as:` 都没有闸门，`console:` 的参数来自补丁文本；要加白名单就得重写动作执行部分，顺手不重写才怪。**而且原版是「一个类里塞了编排 + 校验 + 动作 + 导出 + 统计」**，加签名后单文件会到 1200+ 行，不可测。 |
| **改成「源码编译」形态（像 Custom 的 `bin/`）** | 需要 JDK + `javax.tools` 编译器，且编译产物类名与已加载类同名 → **不能热替换已加载的类**（JVM 限制）。要热替换只能保证「新类名」，那跟 URLClassLoader 是一回事，还多背一个编译器依赖。**而且 Custom 版已经有这套机制了，做两套就是功能重复**（见 §7.1） |
| **把 `console:` / `cmd-as:` 整类删掉** | `say` / 改时间天气 / 改难度这类**一次性运维动作**是热更新最常被要的用途；全删会让 L1 补丁只剩「改数值」，而改数值本来就能改 config.yml 再 `/lb reload`。全删 = 热更新失去独立价值 |
| **做成 JS/脚本引擎** | 与既有约定冲突（自建功能走正式扩展 API + 示例插件工程，不做 JS 引擎）；且脚本引擎的沙箱在 Bukkit 插件里做不到真隔离，只是把 RCE 藏起来 |
| **用「网页面板上传补丁」作为投放通道** | 网页面板有 admin token 就能改 `config.yml`，再加一个上传 = 把「admin token 泄露」升级成「RCE」。**保持网页面板只读展示热更新状态**，投放仍走文件系统 + 签名 |

---

## 3. 安全模型

### 3.1 可信来源与路径限制

| 项 | 规格 |
| --- | --- |
| 补丁目录 | 固定 `<插件数据目录>/HotFix/`，**不可配置**（配置路径 = 自己给自己开后门） |
| 目录逃逸 | 用 `Path.toRealPath()` 解析后比较 `startsWith(folder.toRealPath())`；**拒绝符号链接本身**（`Files.isSymbolicLink()` → 直接拒），因此 symlink / Windows junction 指向目录外一律无效 |
| 文件名 | 沿用原版规则：不含 `/` `\` `..` `:`，必须以 `.hotfix` 结尾（可省略后缀自动补），必须是目录**直属**的普通文件（`Files.isRegularFile` + 父目录同一 inode） |
| 解压目标 | `<HotFix>/.cache/<sanitized-id>/`，加载前先清空；目标路径必须 `resolveSafe()` 归一化后仍在 `.cache/<id>/` 内 |
| 解压内容 | **只解压 `.class` 条目**，其余条目一律忽略（但参与摘要计算）→ 补丁不能往磁盘铺任意文件 |
| ZIP 防护 | 拒绝条目名重复（zip 走私）、拒绝绝对路径、拒绝 `..`、单包 ≤ 16 MB、class 数 ≤ 200、单补丁 class 总量 ≤ 8 MB（可在 config 调） |
| 权限位 | POSIX 下要求补丁文件 owner == 运行用户，且 group/other **不可写**；Windows 跳过（ACL 语义不同），改由「目录必须在数据目录内 + 拒绝链接」兜底 |
| 谁能放文件 | 只有能写插件数据目录的人（服主本人、面板的文件管理、备份还原、SFTP）。**这就是信任边界**：机制无法防御「服主自己的账号被偷」，只能保证「偷来的文件不带签名就进不来」 |

### 3.2 完整性：Ed25519 签名

**方案：Ed25519 数字签名，覆盖补丁包的全部内容。**

选它的理由：JDK 15+ 原生支持（`Signature.getInstance("Ed25519")` / `KeyPairGenerator.getInstance("Ed25519")`），**本仓库不需要新增任何 Maven 依赖**（现有依赖只有 paper-api + sqlite + mysql + junit）；签名 64 字节、公钥 32 字节，配置里贴一行就能用；且 Ed25519 不需要证书链，服主自己就能生成密钥对。

**摘要定义（规范，必须逐字节一致）：**

对包内**除 `hotfix.sig` 以外**的所有条目：

1. 按条目名的 UTF-8 字节序升序排序；
2. 对每个条目拼接：`entryName + 0x00 + entrySize(8 字节大端) + 0x00 + entryContent`；
3. 对整体取 SHA-256 → 32 字节摘要 `D`。

**签名：** `Ed25519` 对 `D` 这 32 字节做签名，结果 64 字节，存为包内 `hotfix.sig`（接受裸 64 字节二进制，或 Base64 文本，二选一，读取时自动识别）。

**公钥放哪：** `<数据目录>/hotfix-keys.txt`，一行一个公钥，格式为 **Base64 编码的 X.509 SubjectPublicKeyInfo**（即 `openssl pkey -pubout` 的 PEM 去掉头尾后的 base64，两者完全一致）。**不放 `config.yml`** —— 因为 `config.yml` 在网页面板的 `EDITABLE_FILES` 白名单里（`WebConfigServer.java:113-115`），放进 config.yml 等于把「网页写权限」变成「签名权限」。公钥文件不在网页编辑白名单里。

**指纹：** 公钥原始 32 字节的 SHA-256 前 8 字节十六进制，前缀 `ed25519:`（例：`ed25519:a1b2c3d4e5f60718`）。日志里显示指纹，服主能一眼确认「这个补丁是谁签的」。

**多签：** 配置多个公钥 → 任意一个验过即可（轮换密钥时新旧公钥可以并存）。

**没配公钥时的行为：**

| 档位 | 行为 |
| --- | --- |
| strict / balanced | **所有补丁一律拒绝**，控制台打一条醒目 WARNING：「热更新已启用但没有配置任何公钥，热更新不可用」，网页面板状态块显示红色「无可信公钥」 |
| permissive | 跳过验签继续加载（并打一条「未验签」的警告） |

**密钥怎么生成与签名（不依赖服务器）：**

```bash
# 1) 生成密钥对（开发机执行，私钥绝不能进服务器）
openssl genpkey -algorithm ED25519 -out lb-signing.key
openssl pkey -in lb-signing.key -pubout -out lb-signing.pub
#    把 lb-signing.pub 的 PEM 头尾去掉，取中间 base64，贴进 plugins/LiteBrawl/hotfix-keys.txt

# 2) 算摘要 + 签名（必须用插件自带的实现，保证与插件算出来的是同一个字节序列）
java --class-path target/classes tools/hotfix-sign/HotfixSigner.java sign patch.hotfix lb-signing.key
#   → 在包内写入 hotfix.sig
java --class-path target/classes tools/hotfix-sign/HotfixSigner.java keygen
#   → 生成 lb-signing.key / lb-signing.pub / 指纹，供上面用
```

**关键设计点：摘要计算只有一份实现。** `com.litebrawl.hotfix.HotfixDigest.compute(Path zip)` 是 public 静态方法，插件与签名工具**共用同一个类**，签名工具用 `java --class-path target/classes` 调它。否则「插件算的摘要」和「工具算的摘要」差一个字节序，验签会永远失败——而这正是本方案最容易翻车的地方。配套要有一个**固定向量测试**（预先算好的 zip → 预期摘要 hex），锁死字节序。

**被否的完整性方案：**

| 方案 | 否掉理由 |
| --- | --- |
| SHA-256 固定清单（`hotfix.sha256` 放包里或放旁边） | 清单和补丁放在一起 → 能改补丁就能改清单，**挡不住任何主动攻击者**，只能挡传输损坏。信任必须来自包外（签名）或带外渠道 |
| MD5 / SHA-1 | 已被攻破，不考虑 |
| 用 jar 签名（JAR 文件签名，jarsigner） | 依赖 JDK 工具链与证书链，服主要维护 keystore；而且和 zip 格式耦合，运维成本远高于 Ed25519 一行 base64 |
| 微信/邮件下发清单之类的带外渠道 | 流程成本高、易失效，不适合「半夜救火」的场景。**签名本身就是带外渠道**（私钥在服主手上） |

### 3.3 补丁动作面（本次设计的重点）

#### 3.3.1 动作白名单总表

**A 类：通知动作（三个档位都允许，无 RCE 面）**

| 动作 | 格式 | 说明 | 与原版差异 |
| --- | --- | --- | --- |
| `broadcast:` | `broadcast:<MiniMessage>` | 全服广播 | 无 |
| `title:` | `title:<主标题>\|<副标题>` | 全服标题 | 无 |
| `sound:` | `sound:<SOUND_NAME>` | 全服音效 | 无 |
| `msg:` | `msg:<玩家名\|all>:<文本>` | 私聊 / 全服无前缀 | 无 |
| `actionbar:` | `actionbar:<文本>` | 动作栏 | 无 |
| `delay:` | `delay:<秒>:<另一个动作>` | 延迟执行内层动作 | **内层动作同样要过白名单**（原版没有，是绕过口子） |

**B 类：执行动作（收敛）**

| 动作 | 档位 strict | 档位 balanced | 档位 permissive |
| --- | --- | --- | --- |
| `console:` | **禁止** | **白名单命令**（下表） | 全开（原版行为） |
| `cmd-as:` | **禁止** | **默认禁止**；`hotfix.allow-player-commands: true` 时仅白名单子命令 | 全开（原版行为） |

**console 白名单（balanced 档默认，全部档位不超过这个集合）：**

| 命令 | 允许的参数形态 | 理由 |
| --- | --- | --- |
| `say` | `<任意文本>` | 纯广播 |
| `time set` | 仅 `day` / `night` / `noon` / `midnight` | 改世界时间；不接受任意数字 |
| `weather` | 仅 `clear` / `rain` / `thunder` | 改天气 |
| `difficulty` | 仅 `peaceful` / `easy` / `normal` / `hard` | 改难度 |
| `gamerule` | 仅 `doDaylightCycle` `doWeatherCycle` `doFireTick` `mobGriefing` `doMobSpawning` `naturalRegeneration` `keepInventory` `showDeathMessages` `doImmediateRespawn` `announceAdvancements` `doTileDrops` `doMobLoot` + `true`/`false`/数值 | 改世界规则；只放这几个不影响玩家资产与命令执行的 |

匹配规则：**按空格分词后**，命令的前 N 个词（N = 白名单条目词数）必须与白名单条目**逐词相等**；再按上表的参数形态校验。`say` 之外的命令都不接受玩家名参数。

**明确排除的命令（白名单里没有，且要在文档里写明原因）：**

`op` `deop` `stop` `reload` `execute` `function` `summon` `setblock` `fill` `clone` `tp` `teleport` `clear` `kill` `give` `whitelist` `ban` `pardon` `ban-ip` `kick` `tellraw` `title` `scoreboard` `tag` `spawnpoint` `ride` `mount` `dismount` `spreadplayers` `tick`

排除理由分三类：

1. **能提权或能执行命令**：`op` `deop` `execute` `function` `tellraw`（clickEvent 跑命令）`title`（clickEvent）`ride` `mount` → 能拿到「以玩家身份执行任意命令」或「给自己权限」。
2. **能改玩家资产或能把玩家踢下线**：`clear` `give` `kill` `kick` `tp` `teleport` `whitelist` `ban` `pardon` → 玩家不可见的资产变更，或用热更新做管理动作（管理动作应该走 `/lb` 的正式命令，那些有权限校验和审计日志）。
3. **与本插件无关且能改世界**：`setblock` `fill` `clone` `summon` `scoreboard` `tag` `spawnpoint` `spreadplayers` `tick` → 不是「运维微调」该做的事。

**cmd-as 的处理（重点）：**

- **默认取消**。原版 `cmd-as:<玩家>:<命令>` 直接 `Bukkit.dispatchCommand(player, command)`，虽然用的是玩家自己的权限，但它把「以玩家身份触发第三方插件的业务逻辑」变成了补丁能力（例如触发某个有副作用的经济插件）。补丁作者已经能用 `rules` 改数值、用 `console:` 白名单做运维，再用 `cmd-as` 就越界了。
- 若服主确实要开：必须显式 `hotfix.allow-player-commands: true`，且目标玩家必须是 OP，命令只允许 LiteBrawl 自己的 `/lb` 与 `/maps` 的白名单子命令（`/lb reload` `/lb status` `/lb boost` `/lb coins` `/lb exp` `/lb backup` `/maps list` `/maps select`）——**不允许任何第三方插件命令**。
- **推荐做法：不开。** 需要这类能力时写进正式功能（`/lb` 的子命令），那有权限校验、有日志、有审计。

#### 3.3.2 规则覆盖（rules）的键策略

`rules` 直接改内存里的 config，这是 L1 补丁的主要能力，必须限定范围。

| 分类 | 规则 | 说明 |
| --- | --- | --- |
| **永远禁止**（任何档位） | `web.` `storage.` `hotfix.` `backup.` `proxy.` | 网页 token / 数据库口令 / 热更新自身开关 / 备份路径 / 跨服路由。整段禁改，避免「补丁把网页 token 改成空」或「把 hotfix.enabled 改成 true 后绕过签名」这类自伤 |
| **高影响（允许 + 强制 WARNING 日志）** | `protection.` `combat.` `world.` `bots.` `language.` `anti-farm.` | 改这些会立刻影响对局或服务行为；`language.default` 会改变全息榜与 NPC 名使用的语言 |
| **其余段（默认允许）** | `bounty.` `kit.` `kit-layouts.` `spawn.` `rules.` `rewards.` `rotation.` `level.` `display.` `chat.` `shop.` `boards.` `scoreboard.` `tab.` `killstreak.` `respawn.` `settlement.` `spectate.` `team.` `lobby-items.` `boost.` `cosmetics.` `prefix` `start-item.` | 这些是数值与展示类参数，改坏的最坏后果是「一局失衡」，可回滚 |

判定粒度：**逐个键**判（前缀匹配），不是整包判。命中禁止前缀 → **整个补丁拒绝加载**（不是静默跳过那一条）——否则服主以为补丁生效了，实际上有一半没生效。命中高影响前缀 → 放行，但打一条 WARNING，并在 `/lb hotfix info` 里标出来。

另外保留原版的值语义：`+N` / `-N` 增量、`remove` 删除、键名带 `+` / `-` 表示列表追加 / 移除。

### 3.4 默认行为

| 项 | 默认 | 理由 |
| --- | --- | --- |
| `hotfix.enabled` | **false** | 总开关。不开 = 目录都不扫、命令直接拒绝。**这是回退保证**：服主升级后不配置，行为与 1.1.0 完全一致 |
| `hotfix.load-on-start` | **false** | 即使 `enabled: true` 也不自动加载。新键名（不是 `auto-load`）是关键——见 §6.1 的兼容陷阱 |
| `hotfix.level` | `balanced` | 推荐档 |
| `hotfix.public-key-file` | `hotfix-keys.txt` | |
| `hotfix.allow-code-patches` | `true`（balanced）/ `false`（strict） | |
| `hotfix.allow-player-commands` | `false` | |
| 首次升级的老 `HotFix/` 目录 | **只提示，不删除** | 启动时检测到目录且里面有 `*.hotfix` → 打 WARNING：「目录里有 N 个旧补丁，本版本要求签名，这些补丁不会被加载；如仍要使用请用 `HotfixSigner` 重新签名，否则可以删掉整个目录」。**不自动删**（不毁数据） |
| 服主的确认步骤 | 两步 | ① 放好 `hotfix-keys.txt`（或决定不开）→ ② `/lb hotfix load <file>` 手动加载；想自动化再把 `load-on-start` 设 true |

**「加载热更新 ≈ 给服务器装插件」这句话要写在 config.yml 注释、README 和 `/lb hotfix policy` 的输出里。** 原版没写清楚，审计 V1 判它高危的根因就是服主不知道这个等价关系。

### 3.5 失败模式与可观测性

| 场景 | 行为 | 是否拒绝启动 |
| --- | --- | --- |
| 验签失败 | 拒绝该补丁；日志 `[热更新] 拒绝 <file>：签名校验失败（已试 N 个公钥，均不匹配）` | 否 |
| 包内缺 `hotfix.yml` / `api` 不认识 / `requires` 不匹配 | 跳过该补丁并打 WARNING | 否 |
| 规则键命中禁止前缀 | 拒绝整个补丁；日志点名是哪个键 | 否 |
| 动作不在白名单 | 拒绝整个补丁；日志点名是哪条动作 | 否 |
| `module` 类不存在 / 不实现 `HotfixModule` / 类名已被加载 | 拒绝该补丁 | 否 |
| `module.enable()` 抛异常 | 回滚已覆盖的配置 + 关闭 ClassLoader；补丁标记失败 | 否 |
| `enabled: false` | 任何加载命令回「热更新未启用」；启动不扫目录 | 否 |
| 没有任何可加载的补丁 | **不视为错误**，只在启动时打一条 INFO | 否 |
| 多个补丁、其中一个坏 | 好的继续加载，坏的单独报错 | 否 |

**原则：热更新失败永远不让服务器起不来。** 热更新是增强功能，它坏了不该让整服开不了机。

**可观测性（三处）：**

1. **控制台日志**：统一前缀 `[热更新]`，每次加载 / 拒绝 / 卸载都打一行，含补丁 id、文件名、来源（`auto` / `admin`）、结果、指纹（签名通过时）。高影响键命中额外打 WARNING。
2. **网页面板**：
   - state JSON 加回 `"hotfixes"` 字段，**保持原版的逗号拼接字符串形态**（`"id1,id2"`），避免破坏既有外部消费者（监控脚本、面板 JS）；
   - 另加 `"hotfixDetail"` 数组（id / 描述 / 文件名 / 加载时间 / 状态 / 失败原因），供面板的「热更新」区块展示；
   - `index.html` 的状态块加回「热更新」格子，并加一个只读列表区。**面板不提供上传**（§2.3）。
3. **游戏内命令**：`/lb hotfix list` / `info <id>` / `check <file>` / `policy` / `keys`（见 §3.6）。

### 3.6 命令与配置规格

**命令格式**（`/lb` 的子命令，全部需要 `litebrawl.hotfix` 权限节点，默认 op）：

```
/lb hotfix list                 列出已加载的补丁（id、描述、规则数、是否含模块）
/lb hotfix info <id>            详情：来源文件、加载时间、覆盖的每个键、命中的高影响键
/lb hotfix check <file>         只校验不加载：结构、api、requires、验签结果、动作白名单、规则键判定
/lb hotfix load <file>          加载一个补丁（等价原版的 apply）
/lb hotfix reload <id>          卸载后重新加载同一个文件
/lb hotfix reloadall            重新加载全部
/lb hotfix unload <id>          卸载并还原被覆盖的配置
/lb hotfix export <id>          把当前覆盖导出成新的 .hotfix
/lb hotfix policy               显示当前档位与全部生效的白名单（给服主自查用）
/lb hotfix keys                 显示已配置的公钥指纹
```

**权限节点**：`litebrawl.hotfix`（`default: op`），独立于 `litebrawl.admin`。理由：加载热更新 ≈ 装插件，权限应比「改配置」更严一档；服主可以把 `litebrawl.admin` 给运营，但不给 `litebrawl.hotfix`。

**配置段**（`config.yml` 的 `hotfix:` 段，替换现在的 3 行注释）：

```yaml
hotfix:
  # 总开关。false = 完全不碰 HotFix/ 目录，/lb hotfix 全部拒绝。
  # 本版本默认关闭：不配置就等于 1.1.0 的行为。
  enabled: false

  # 启动时自动加载 HotFix/ 下的补丁。
  # 注意：这是新键名（不是老版本的 hotfix.auto-load），老配置里的旧键会被忽略并告警。
  load-on-start: false

  # 安全档位：
  #   strict     —— 只允许声明式补丁，且必须签名；禁止任何代码模块与 console 动作
  #   balanced   —— 允许声明式补丁（必须签名）+ 允许带签名的代码补丁；console 走白名单
  #   permissive —— 不要求签名，允许代码模块与任意 console/cmd-as 动作（= 原版行为）
  level: balanced

  # 公钥文件：每行一个 Base64 的 Ed25519 公钥（X.509 SubjectPublicKeyInfo）。
  # 文件不在网页面板的可编辑白名单里 —— 公钥不要放进 config.yml。
  public-key-file: hotfix-keys.txt

  # 是否允许带 .class 的代码补丁（strict 档强制 false；Custom 版强制 false）。
  allow-code-patches: true

  # 是否允许 cmd-as: 动作（以玩家身份执行命令）。默认 false；
  # 即使打开也只允许 LiteBrawl 自己的白名单子命令，且目标必须是 OP。
  allow-player-commands: false

  # console: 动作的命令白名单（balanced 档）。按空格分词后逐词比较。
  console-commands:
    - say
    - time set
    - weather
    - difficulty
    - gamerule

  # 永远不允许被补丁覆盖的配置段前缀（命中即拒绝整个补丁）。
  rule-deny-prefixes:
    - web.
    - storage.
    - hotfix.
    - backup.
    - proxy.

  # 允许但会打 WARNING 的配置段前缀（改了立刻影响对局）。
  rule-warn-prefixes:
    - protection.
    - combat.
    - world.
    - bots.
    - language.
    - anti-farm.

  # 体积上限（防 zip 炸弹与磁盘写满）。
  max-patch-bytes: 16777216
  max-class-files: 200
  max-class-bytes: 8388608
```

---

## 4. 分档方案（真实可区分的三档）

### 4.1 档位 A：`strict`（最严格）

| 维度 | 内容 |
| --- | --- |
| 服主要做的配置 | 放 `hotfix-keys.txt`（Ed25519 公钥）、`level: strict`、`enabled: true`、可选 `load-on-start: true` |
| 信任模型 | **只信自己的签名**。没有签名的补丁一律拒绝，包括服主自己手改的 |
| 允许的能力 | 只有 L1 声明式能力：配置覆盖（限白名单段）+ 通知类动作。**禁止** `.class` 模块、**禁止** `console:`、**禁止** `cmd-as:` |
| 攻击面 | 近似为零：没有第三方代码被执行（唯一的代码是插件自己的）；配置改动限死在游戏数值段；`web.` / `storage.` / `hotfix.` 永远改不到。残余风险 = 「一个签名补丁把赏金改成 9999」 |
| 失败表现 | 未签名 / 含 `.class` / 含 `console:` 的补丁一律拒绝并说明原因；**不影响启动** |
| 运维成本 | 每次改数值都要重新打包 + 签名（比 balanced 多一步）；代码 bug 无法热修，只能冷重启 |

### 4.2 档位 B：`balanced`（**推荐**）

| 维度 | 内容 |
| --- | --- |
| 服主要做的配置 | 放 `hotfix-keys.txt`、`level: balanced`、`enabled: true`；`load-on-start` 建议先 false，手动 `/lb hotfix load` 试几次再开 |
| 信任模型 | **只信自己的签名**（含代码补丁）；但动作面另有一层收敛——签名包也只能跑白名单命令 |
| 允许的能力 | L1 声明式 + L2 代码补丁（**必须签名**）；`console:` 白名单 5 条命令；`cmd-as:` 默认关 |
| 攻击面 | 签名私钥泄露 = 整服接管（这是本档的**唯一**高危路径，私钥在服主手上）；签名包内部的动作面已被白名单再收一道（能跑 `say`/改时间/改天气/改难度/改 gamerule，**不能** op / stop / execute / give / tp） |
| 失败表现 | 同 strict；外加「含白名单外动作的签名包」被拒 —— 这意味着服主自己写的补丁写错一个动作名也会被拒，日志会点名 |
| 运维成本 | 签名多一步；换 bug 可以热修（这是 hotfix 的核心价值） |

### 4.3 档位 C：`permissive`（宽松 ≈ 原版）

| 维度 | 内容 |
| --- | --- |
| 服主要做的配置 | `level: permissive`、`enabled: true`；可以不配公钥（不验签） |
| 信任模型 | **信目录** —— 任何能往 `HotFix/` 里写文件的人，等于能执行任意代码 |
| 允许的能力 | 与原版 v2 一致：`.class` 模块 + 任意 `console:` + 任意 `cmd-as:` |
| 攻击面 | **= 整服接管**。任何文件写入者（面板的文件管理、备份还原、SFTP 弱口令、误放的整合包）都能在下次重启时以服务器进程权限执行代码。可 op、可读 MySQL 口令、可写任意文件。与审计 V1 判定等价 |
| 失败表现 | 与原版一致（结构错就跳过） |
| 运维成本 | 最低，但也最容易出事 |

### 4.4 推荐与理由

**推荐 `balanced`（档位 B）。**

理由：

1. **它是唯一「保留热更新存在意义」的档。** strict 砍掉了代码补丁 → 紧急线上 bug 只能冷重启，那热更新就只是「带版本管理的 config 覆盖」，不如直接改 `config.yml` + `/lb reload`（这个能力早就有了）。permissive 则是审计 V1 原样复活。balanced 保留了「签名包可以带代码」这一条真正的救急通道。
2. **它把「一份签名」和「一份权限」解耦。** 签名解决「这个补丁是不是我发的」；动作面白名单解决「我发的补丁能不能干超出预期的事」。两层叠加后，即使签名私钥泄露，攻击者能拿到的也只是「能改游戏数值 + 跑 5 条无害命令」，而不是整服接管。strict 是把这层冗余砍掉换 simplicity；balanced 是留着它。
3. **服主成本可接受。** 多出来的是「生成一对密钥 + 每次补丁签一次名」。密钥一次性生成；补丁通常一两周才发一次。这个成本换来的是「文件被掉包也进不来」。
4. **默认关闭让升级平滑。** `enabled: false` 起步，服主先在测试服上试 `balanced`，确认没问题再开 `load-on-start`。任何时候想退回 1.1.0 的行为，只要改一个配置键，不用发新 jar。

**什么时候该选 strict：** 服主不需要热修代码 bug（只改数值），或者服主对「签名私钥在开发机上」这件事不放心（strict 的攻击面不依赖私钥安全）。

**什么时候该选 permissive：** 只在「这台服是纯测试机、且补丁目录只有服主自己能写」时选。生产服不建议。

---

## 5. 接口与类结构（规格，不含实现）

```
com.litebrawl.hotfix
├── HotfixModule.java      接口（沿用原签名）
├── HotfixLoader.java      编排：扫描 / 加载 / 卸载 / 事务回滚 / 统计
├── HotfixPolicy.java      档位、键策略、动作白名单、公钥集合（读配置后不可变）
├── HotfixVerifier.java    验签 + 指纹 + 摘要调用
├── HotfixDigest.java      规范摘要（public static，供签名工具共用）
└── HotfixActionRunner.java 动作解析与执行（含白名单判定）

com.litebrawl.util
└── （复用现有 Msg / AtomicFiles）
```

**接口签名（规格）：**

```java
public interface HotfixModule {
    void enable(LiteBrawlPlugin plugin, FileConfiguration manifest) throws Exception;
    default void disable() {}
}
```

```java
public final class HotfixLoader {
    public HotfixLoader(LiteBrawlPlugin plugin, HotfixPolicy policy);
    public File folder();
    public void ensureFolder();
    public void autoLoad();                  // 启动时调用；policy.loadOnStart() 为 false 时直接返回
    public String apply(String fileName);     // null = 成功，否则是失败原因
    public String unload(String id);
    public String reload(String id);
    public int reloadAll();
    public List<String> describe();
    public List<String> info(String id);
    public List<String> check(String fileName);   // 只校验不加载
    public String export(String id);
    public List<String> loadedIds();
    public void unloadAll();
}
```

```java
public final class HotfixPolicy {
    public enum Level { STRICT, BALANCED, PERMISSIVE }
    public static HotfixPolicy from(LiteBrawlPlugin plugin);
    public Level level();
    public boolean enabled();
    public boolean loadOnStart();
    public boolean requireSignature();
    public boolean allowCodePatches();
    public boolean allowPlayerCommands();
    public List<String> trustedKeyIds();             // 公钥指纹
    public boolean consoleAllowed(String commandLine); // 白名单判定
    public boolean playerCommandAllowed(String cmd);   // cmd-as 白名单判定
    public RuleVerdict classifyRuleKey(String path);  // ALLOWED / WARN / DENY
}
```

```java
public final class HotfixDigest {
    public static byte[] compute(Path zip) throws IOException;   // 规范摘要
    public static String toHex(byte[] digest);
}
```

**插件侧接线（`LiteBrawlPlugin`）**：恢复 `hotfixes` 字段、`hotfixes()` getter、`applyRuntimeOverrides(Map<String,Object>)`（热更新写内存配置用），`onEnable` 里在 `applyWorldRules()` 之前调 `hotfixes.autoLoad()`，`onDisable` 里 `hotfixes.unloadAll()`。`warnLegacyHotFixFolder()` 改写成「检测到旧补丁目录 → 提示签名要求」。

---

## 6. 兼容性影响清单

### 6.1 老 `config.yml` 的 `hotfix:` 段 —— **有一个必须处理的陷阱**

老版本（1.0.x / 1.1.0 之前）的老配置里是：

```yaml
hotfix:
  auto-load: true
```

**如果新版本沿用 `hotfix.auto-load` 这个键名，老配置里的 `true` 会被读出来 → 升级后自动加载直接是开的** —— 正好把这次要修的默认值（默认关）抵消掉。这是本次设计里最容易踩、后果最严重的兼容坑。

处理方案：

1. **新键改名为 `hotfix.load-on-start`**，默认值 `false`。老配置里没有这个键 → 读到默认 false → **不会意外自动加载**。
2. 启动时检测到旧键 `hotfix.auto-load` 存在 → 打一条 WARNING：「检测到旧版 `hotfix.auto-load` 键，已忽略（本版本用 `hotfix.load-on-start`，默认关闭）；如需自动加载请手动改名并确认公钥已配置」。
3. 老键不删除、不报错（Bukkit 不校验未知键），服主可以自己删。

**这一条要写成回归测试**（见 §8.3 用例 36）。

### 6.2 老 `HotFix/` 目录里的旧补丁

| 项 | 结论 |
| --- | --- |
| manifest 格式 | 兼容。`api: 2` 的旧补丁照常解析；**`API_VERSION` 保持 2 不变**，不升版本（升了等于作废所有历史补丁） |
| 加载行为 | strict / balanced 档：旧补丁没有 `hotfix.sig` → **拒绝加载**，日志说明「未签名」。permissive 档：照旧可加载 |
| 含 `.class` 的旧补丁 | strict：拒绝。balanced：需要签名。permissive：照旧 |
| 含 `console:` 的旧补丁 | strict：拒绝。balanced：只有白名单命令能过。permissive：照旧 |
| 目录处理 | **不自动删除**，只提示。老补丁的 `id` 可能与新补丁冲突 → 加载时按 id 去重（沿用原版 `loaded.containsKey(id)` 逻辑） |
| 目录位置 | 沿用 `HotFix/`（不改成小写），避免老服主的目录突然「消失」 |

### 6.3 已有 state JSON 的 `hotfixes` 字段

- 该字段是 `/api/state` **动态生成**的，不是磁盘上的持久化文件 → 没有「旧文件要迁移」的问题，只有「外部消费者会不会因为字段变了而炸」。
- 原版形态：`"hotfixes":"id1,id2"`（逗号拼接字符串）。**恢复时保持这个形态**，避免既有监控脚本 / 面板 JS 解析失败。
- 详细列表另开 `"hotfixDetail":[{...}]` 字段，不动 `hotfixes`。
- 网页 `index.html` 的「热更新」格子（`${s.hotfixes || '无'}`）按原样加回。

### 6.4 数据库 / 权限节点 / 命令注册

| 项 | 影响 |
| --- | --- |
| 数据库 | **无影响**。热更新不碰任何表结构、不碰 `Profile.settings`。规则覆盖只作用于内存里的 config，不落库 |
| 权限节点 | 新增 `litebrawl.hotfix`（`default: op`），与 `litebrawl.admin` 并列而非包含。`plugin.yml` 里补一段声明即可（现有 `litebrawl.admin` / `litebrawl.bypass.build` / `litebrawl.bypass.lethal` 不动） |
| 命令注册 | **无需新命令**：`/lb hotfix` 是 `litebrawl` 命令下的子命令（`RootCommand.java:84` 分发），恢复子命令即可。`plugin.yml` 里 `litebrawl` 命令不写 `permission`（现有注释说明：写了会把 `/lb lang` 也挡掉），管理类子命令逐个校验 → `hotfix` 子命令里校验 `litebrawl.hotfix` |
| 监听器 / 任务 | 无新增、无变更 |
| `Settings` | 恢复 `hotfix*` 字段快照（`Settings.reload()` 时一次性抓好，和现有 `web.*` 快照风格一致） |
| 版本号 | 1.1.1；`CHANGELOG.md` 要把「恢复热更新」写成一条 **Breaking**（默认关闭、动作面收紧、命令白名单化） |

### 6.5 老版本打过的补丁会不会失效

| 情形 | 结果 |
| --- | --- |
| 补丁只在内存里生效 | 重启后靠 `load-on-start` / 手动 load 重新加载。老补丁格式仍可解析，但 balanced/strict 下因缺签名被拒 → **需要在 CHANGELOG 里明写**：「1.1.1 起热更新默认要求签名，老补丁需用 `HotfixSigner` 重新签名」 |
| 补丁里用了 `console:op xxx` 之类 | balanced 档下整包被拒 → 服主会以为「补丁坏了」。日志必须点名是哪条动作被拒 |
| 补丁里的 `.class` 模块 | balanced 档需签名；且模块类名若是「曾经加载过的新类名」—— 重启后类没了，可以再加载；但**同一次运行内**同名类不能重载（原版的 `loaded.containsKey(id)` 去重仍然有效） |

---

## 7. 与其它两条线的交叉

### 7.1 Custom 版（`bin/` 源码编译 + 运行时类加载隔离 + payload 同步）

**结论：Custom 版只提供 L1 声明式热更新，L2 代码补丁强制禁用。**

理由与依据：

1. **功能不重复。** Custom 的 `bin/` 已经覆盖「改代码」——服主改 `plugins/LiteBrawl-Custom/bin/` 里的源码，重启即生效（`docs/custom-bin.md` 第 2 节：jar 带源码载荷 → 启动同步到 `bin/` → `javax.tools` 现场编译 → `CoreClassLoader` 子优先装载）。热更新再叠一层「运行时装载新 class」，两套改代码的路径并存，服主会分不清「我改了 bin 到底生效没」。**分工定为：Custom 用 bin/ 改代码，热更新只做数值与临时活动。**
2. **类加载不冲突，但语义会打架。** Custom 的加载链是 `BootPlugin`（app CL）→ `CoreClassLoader`（子优先加载 `com.litebrawl.*`，`boot/` 除外）。原版 `HotfixLoader` 用 `plugin.getClass().getClassLoader()` 作 parent → 在 Custom 里那是 `CoreClassLoader` → 热更新模块能看见 bin 编译出来的核心类，**技术上不冲突**。但 Custom 的 `CoreClassLoader` 明确规定「`com.litebrawl.*` 在 bin 产物里找不到就抛 `ClassNotFoundException`，不回落 jar 内置旧核心」（禁止混版）。热更新再引入第三个来源（URLClassLoader 的 class），一旦模块里引用了核心类，就可能出现「同一运行期三处版本」的情况。Custom 的 `BinFallback` 那条「宁可整份回退，也不要半新半旧」的原则在这里同样适用 → 所以干脆不提供 L2。
3. **「类不能卸载」是 Custom 版明确写下的限制**（`docs/custom-bin.md` 第 2.3 节：「类不能卸载 → 改代码必须重启，不做假热重载」）。热更新的 `unload` 只能还原配置，关掉 `URLClassLoader` 也卸不掉类 → Custom 版做 L2 会得到一个「显示为已卸载、实际代码还在内存里」的假象。
4. **目录天然隔离。** Custom 的数据目录是 `plugins/LiteBrawl-Custom/`，热更新目录是 `<数据目录>/HotFix/` → `plugins/LiteBrawl-Custom/HotFix/`，与 `bin/`、`build/`、`bin-manifest.txt`、`bin-state.txt` 互不干扰；payload 同步（未改覆盖 / 已改保留）也不会碰到 `HotFix/`。

**实现层怎么判定「这是 Custom 版」：** 不能靠 `config.yml` 的 `custom-bin.enabled`（标准版的 config.yml 里没有这一段，但**从 Custom 升到标准版的服主，磁盘上的 config.yml 仍留着 `custom-bin.enabled: true`** → 会误判）。可靠判定是看类加载器：

```
isCustomBuild = plugin.getClass().getClassLoader().getClass().getName()
                 .equals("com.litebrawl.boot.CoreClassLoader")
```

（Custom 版的核心类由 `CoreClassLoader` 装载，标准版是 Bukkit 的 `PluginClassLoader`。）判定为 Custom 时：`allow-code-patches` 强制 false、`cmd-as` 强制 false，并在 `/lb hotfix policy` 输出里说明原因。要留逃生口可加 `hotfix.force-allow-code`（默认 false）。

**Custom 版还需要注意的：** 热更新覆盖 `config.yml` 内存值后，`Custom` 的 `BinOptions.read()` 是**在核心 `onEnable` 之前**读的 config（boot 层自己读 `config.yml`），热更新在核心 `onEnable` 之后才跑 → **热更新改不了 `custom-bin.*` 这一段的效果**（boot 已经读完了）。好在 `custom-bin.*` 本来就在「永远禁止覆盖」的段里（`hotfix.` 段本身 + 本来就不该被热更新改），行为一致。

### 7.2 多语言（i18n 分支的 `LanguageService`）

**结论：语言文件**不**纳入热更新；语言文件本来就靠 `/lb reload` 生效，不需要热更新。**

依据（i18n 合并产物 `f755520`）：

1. `LanguageService.load()`（`chat/LanguageService.java:179-191`）每次都**重读磁盘上的 `lang/` 目录**并重建 `LangCatalog`；
2. `LiteBrawlPlugin.reloadRuntime()`（`LiteBrawlPlugin.java:438-443`）里依次调 `settings.reload()` → `languages.load()` → `messages.load()` → 各组件 `load()`；
3. `/lb reload` 走的是 `reloadConfig()` + `reloadRuntime()`（`LiteBrawlPlugin.java:432-435`）。

→ **服主改 `plugins/LiteBrawl/lang/zh_CN.yml` 后 `/lb reload` 就生效，不需要重启，更不需要热更新。** 把语言文件塞进热更新会平白造出第二套文案生效顺序（config 覆盖 vs 语言文件覆盖），且多语言的核心是「按玩家语言取文案」，热改一个语言文件会造成「中英不同步」。

**但热更新与 i18n 有三处真实交叉，必须写进文档：**

| 交叉点 | 说明 |
| --- | --- |
| `language.default` 可被覆盖 | 它在 config 里 → 热更新能改 → `reloadRuntime()` 会重建 `LangCatalog` → **全息排行榜与 NPC 名（按服务器默认语言的那两类）会立刻换语言**。这是热更新对 i18n 唯一有实际影响的路径。因为 `language.` 在「高影响段」里，会打 WARNING |
| legacy 文案键覆盖不生效 | `LanguageService.importLegacyOnce()` 只在 `.legacy-imported` 标记不存在时搬一次。旧 config 里的展示类键（`prefix` / `start-item.name` / `killstreak` 文案等）已经被搬进语言文件 → 热更新再覆盖这些 config 键，**文案不会跟着变**（`catalog` 已经从语言文件取）→ 必须写进文档，否则服主会以为「补丁没生效」 |
| 通知类动作绕过语言 | `broadcast:` / `msg:` / `title:` 的文本来自补丁本身，**不走 `LangCatalog`** → 补丁发的广播是单语（MiniMessage 原文）。这与「全服广播按每个玩家自己的语言发送」的既有约定冲突 → **规范要求：面向玩家的通知类动作，在多语言服上应由服主在补丁里为每个语言各发一条，或用 `msg:` 逐玩家发送**。这条要写进 `/lb hotfix policy` 的输出与文档 |

---

## 8. 工作量估算

### 8.1 涉及文件清单

**新增（生产代码 6 个 + 工具 1 个 + 文档 1 份）**

| 文件 | 类型 | 行数量级 |
| --- | --- | --- |
| `src/main/java/com/litebrawl/hotfix/HotfixLoader.java` | 重新实现（编排） | 420–480 |
| `src/main/java/com/litebrawl/hotfix/HotfixModule.java` | 原样恢复 | 18 |
| `src/main/java/com/litebrawl/hotfix/HotfixPolicy.java` | 新（档位/白名单/键策略） | 220–280 |
| `src/main/java/com/litebrawl/hotfix/HotfixVerifier.java` | 新（验签/指纹） | 140–180 |
| `src/main/java/com/litebrawl/hotfix/HotfixDigest.java` | 新（规范摘要，与工具共用） | 60–80 |
| `src/main/java/com/litebrawl/hotfix/HotfixActionRunner.java` | 新（动作解析与执行） | 200–260 |
| `tools/hotfix-sign/HotfixSigner.java` | 新（开发期工具：keygen/sign/verify/inspect） | 150–200 |
| `docs/hotfix.md` | 新（服主使用手册） | 250–350 |

**新增（测试 5 个）**

| 文件 | 行数量级 | 用例数 |
| --- | --- | --- |
| `test/.../hotfix/HotfixPathTest.java` | 120–150 | 12 |
| `test/.../hotfix/HotfixPolicyTest.java` | 180–220 | 14 |
| `test/.../hotfix/HotfixVerifierTest.java` | 140–170 | 9 |
| `test/.../hotfix/HotfixDigestTest.java` | 60–80 | 3 |
| `test/.../hotfix/HotfixActionTest.java` | 200–240 | 16 |

**修改（10 个源/配置文件 + 5 份文档）**

| 文件 | 改动量级 |
| --- | --- |
| `LiteBrawlPlugin.java` | +35 / −12（字段、getter、`applyRuntimeOverrides`、`autoLoad`、`unloadAll`、帮助文案、legacy 目录提示） |
| `Settings.java` | +28 / −0（hotfix 配置快照 + getter） |
| `command/RootCommand.java` | +150 / −10（9 个子命令 + `policy`/`keys` + 权限校验） |
| `web/WebConfigServer.java` | +30 / −0（state JSON 的 `hotfixes` + `hotfixDetail`） |
| `resources/config.yml` | +35 / −4（`hotfix:` 段重写） |
| `resources/plugin.yml` | +6 / −1（`litebrawl.hotfix` 权限 + 描述） |
| `resources/web/index.html` | +28 / −1（状态块 + 只读列表） |
| `.github/workflows/release.yml` | +14 / −0（示例补丁打包 + 附件） |
| `.gitignore` | +1 / −0（`*.hotfix`） |
| `README.md` / `README.en.md` / `COMPAT.md` / `CONTRIBUTING.md` / `CHANGELOG.md` | 每份 +30~80 / −20~60 |

**删除**：无。本次是重新实现，不回滚 `794ae03`。

### 8.2 代码量级汇总

| 类别 | 行数 |
| --- | --- |
| 新增生产代码 | 1060–1300 |
| 新增测试 | 700–860（54 个用例） |
| 新增工具 | 150–200 |
| 新增文档 | 250–350 |
| 修改既有代码与配置 | 300–380 |
| 修改既有文档 | 200–320 |
| **合计** | **≈ 2000–2500 行** |

**新增 Maven 依赖：0**（Ed25519 用 JDK 21 原生 API）。

**人日估算（按本仓库现有风格与测试基建）：**

| 阶段 | 人日 |
| --- | --- |
| Policy / Verifier / Digest + 单测（纯逻辑，不碰 Bukkit） | 0.5–1 |
| Loader + ActionRunner + 接线（Settings / 命令 / config / plugin.yml） | 1–1.5 |
| 代码补丁能力（URLClassLoader）+ 事务回滚 | 0.5–0.75 |
| 网页可观测性 + 文档 + workflow + CHANGELOG/README | 0.5–0.75 |
| 真实 Paper 1.21.1 起服验证 + 攻击面自测 | 0.5–1 |
| **实现合计** | **3–5 人日** |
| 1.1.1 发版（两个仓库、分支、workflow、Release） | 另计 0.5 |

### 8.3 测试用例清单

**签名与完整性（`HotfixVerifierTest` / `HotfixDigestTest`）**

1. 签名正确 → 加载通过
2. 改 manifest 一个字节 → 验签失败
3. 包内塞一个摘要未覆盖的额外 `.class` → 验签失败（摘要覆盖全部条目）
4. 缺 `hotfix.sig` 且 `require-signature=true` → 拒绝
5. 没有任何配置公钥 → 拒绝 + 明确日志
6. 公钥格式非法（base64 解出来不是 32 字节 / 不是合法 X.509）→ 忽略该公钥并告警，不影响其它公钥
7. 多公钥：任一验过即通过
8. `hotfix.sig` 是 Base64 文本 vs 裸 64 字节，两种都能验过
9. **固定向量**：`HotfixDigest.compute()` 对预先构造的 zip 必须得到预期 hex（锁死字节序）
10. **跨工具一致性**：用 `HotfixSigner` 签出来的包，插件能验过（这条是防「两边算的摘要不一样」的关键用例）

**路径与来源（`HotfixPathTest`）**

11. 文件名带 `../` → 拒绝
12. 绝对路径 / Windows 盘符 → 拒绝
13. 子目录里的 `.hotfix` → 拒绝（只认直属）
14. 符号链接指向目录外 → 拒绝
15. 非 `.hotfix` 扩展名 → 拒绝
16. ZIP 条目名 `../../evil.class` → 拒绝解压（ZIP Slip）
17. ZIP 内重名条目 → 拒绝
18. class 数量 / 体积超上限 → 拒绝加载

**动作面（`HotfixActionTest`）**

19. `console:op someone`（balanced）→ 拒绝整包
20. `console:say hi`（balanced）→ 通过
21. `console:time set day` → 通过；`console:time set 1000` → 拒绝
22. `console:stop` / `console:reload` / `console:execute ...` → 拒绝
23. `console:gamerule doFireTick false` → 通过；`console:gamerule commandBlockOutput true` → 拒绝（不在白名单）
24. `cmd-as:` 默认 → 拒绝
25. `cmd-as` 打开后：`/lb status` 允许、第三方插件命令拒绝、非 OP 目标拒绝
26. 未知动作前缀 → 拒绝
27. `delay:5:console:op x` → 拒绝（内层动作同样过白名单）
28. `delay:5:broadcast:hi` → 通过
29. 动作参数里含 `:` 的解析（`cmd-as` 用第一个冒号切分）

**规则覆盖（`HotfixPolicyTest`）**

30. 白名单前缀内的键 → 允许
31. `web.token` → 拒绝整包
32. `storage.*` → 拒绝整包
33. `hotfix.enabled` → 拒绝整包（补丁不能改自己的开关）
34. `protection.seconds` → 允许 + 标记为高影响
35. `+N` / `-N` 增量、`remove`、列表 `+`/`-` 的语义正确
36. 模块初始化失败 → 配置回滚（原事务逻辑的回归）

**档位与默认（`HotfixPolicyTest` / 集成用例）**

37. strict 档：含 `.class` 的包 → 拒绝
38. balanced 档：签名包含 `.class` → 通过
39. permissive 档：无签名包 → 通过
40. `enabled=false` → 加载命令全部拒绝，且启动不扫目录
41. `load-on-start=false` → 启动不自动加载
42. **老配置里存在 `hotfix.auto-load: true` → 不被当作新键**（§6.1 的兼容陷阱，必须有回归用例）
43. `level` 缺失 → 默认 balanced；`level` 值非法 → 落到 balanced 并告警

**兼容与其它（集成用例）**

44. 老补丁（`api: 2`，无签名）在 permissive 下能加载
45. state JSON 里 `hotfixes` 存在且为逗号拼接字符串；`hotfixDetail` 为数组
46. Custom 版判定（`custom-bin` 构建）→ 含 `.class` 的包被拒
47. 语言交叉：`language.default` 被覆盖 → 全息榜语言随之变化；legacy 文案键覆盖 → 文案不变（写进文档的已知限制）

### 8.4 实施顺序（每步都能单独验证）

| 步骤 | 内容 | 验证方式 |
| --- | --- | --- |
| **1** | `HotfixPolicy` + `HotfixDigest` + `HotfixVerifier`（纯逻辑，不碰 Bukkit）+ 三个测试类 | `mvn test` 全绿；**摘要固定向量通过**（这一步就把最大的翻车点排掉） |
| **2** | `HotfixActionRunner` + `HotfixLoader` 骨架（先只支持 `rules` + A 类动作，**不支持 module**） | 单测跑通动作白名单与规则键判定 |
| **3** | 接线：`Settings` / `RootCommand` / `config.yml` / `plugin.yml` / `LiteBrawlPlugin` | 起服 → `/lb hotfix policy` 有输出 → 手动 load 一个声明式补丁生效 |
| **4** | 代码补丁能力（`URLClassLoader` + `HotfixModule` + 事务回滚） | 用一个最小模块验证加载、失败回滚、`unload` |
| **5** | 网页可观测性（state JSON + `index.html`）+ 旧 `hotfixes` 字段形态核对 | 打开面板看到列表；旧脚本解析不报错 |
| **6** | 文档：`docs/hotfix.md` + README（中英）/ COMPAT / CONTRIBUTING / CHANGELOG + release workflow + `.gitignore` | 文档里的命令与实际行为逐条对得上 |
| **7** | **真实 Paper 1.21.1 起服验证 + 攻击面自测**（伪造签名 / 路径穿越 / 白名单绕过 / 符号链接） | 每条攻击用例都能在日志里看到「拒绝」 |

第 1 步就能拿到可回归的判据；第 3 步是「通路打通」的最小可验证点。

---

## 9. 风险与回退

### 9.1 实现期最可能出问题的地方

| 风险 | 表现 | 应对 |
| --- | --- | --- |
| **摘要两边算的不一样** | 验签永远失败，服主以为签名机制坏了 | 摘要**只有一份实现**（`HotfixDigest`），签名工具用 `--class-path target/classes` 调它；固定向量测试锁死字节序；`HotfixSigner` 与插件跑同一份代码 |
| **类加载边界** | 模块类里引用核心类时 `ClassCastException` / `NoClassDefFoundError` | `api` 字段同时表示 manifest 版本与接口版本；模块只允许实现 `HotfixModule`；`Class.forName(name, false, loader)` 先不初始化（沿用原版） |
| **事务回滚不干净** | 模块初始化失败后配置半改 | 沿用原版的顺序：**先备模块 → 再动配置 → 失败则回滚配置 + 关 ClassLoader**；并保留 `previous` 快照 |
| **Windows 符号链接 / junction 行为差异** | 路径检查在 Windows 上形同虚设 | 用 `toRealPath()` 比较 + 直接拒符号链接；Windows 额外做「目录必须在数据目录内」 |
| **老配置 `hotfix.auto-load: true` 被误读** | 升级后自动加载意外开启 | 新键名 `load-on-start`（§6.1）+ 专门回归用例 42 |
| **state JSON 形态变了** | 既有监控脚本 / 面板 JS 解析失败 | `hotfixes` 保持逗号拼接字符串；细节另开 `hotfixDetail` |
| **i18n 交叉误判** | 服主以为热更新能改文案，其实改不了 | 写进 `docs/hotfix.md` 的「已知限制」：`language.default` 可改、legacy 文案键不可改、通知动作是单语 |
| **规则键白名单误伤** | 服主改了 `lobby-items.xxx` 却被拒 | 前缀表做成配置项（`rule-deny-prefixes` / `rule-warn-prefixes`），服主可自行放开；日志必须点名是哪个键 |
| **动作白名单误伤** | 服主写了 `console:time set 1000` 被拒 | 日志点名是哪条动作、哪一段不匹配；`/lb hotfix check` 在加载前就能报出来 |

### 9.2 分阶段验证

1. **纯逻辑层**（步骤 1–2）：`mvn test` 覆盖判据，不起服。
2. **接线层**（步骤 3）：起服 → 手动加载一个声明式补丁 → 改一个数值 → 观察生效 → `unload` → 观察还原。
3. **代码层**（步骤 4）：最小模块 → 加载 → 故意抛异常 → 验证配置回滚。
4. **攻击面自测**（步骤 7）：每条攻击用例都要在日志里看到明确的「拒绝」字样，而不是静默跳过。

### 9.3 怎么干净地回到「无热更新」

三道闸，从轻到重：

1. **配置闸（不发版即可回退）**：`hotfix.enabled: false` → 目录不扫、命令全拒、行为与 1.1.0 完全一致。**这是默认状态**，所以「升级后不配置」本身就是一种回退。
2. **代码闸（1.1.2 可选）**：本次是**纯新增**代码，回退 = 删掉 `hotfix/` 包 + 4 处引用改回提示桩 + `config.yml` 段改回注释 + 删权限节点 ≈ **反向做一次 `794ae03`**，有现成参照，风险低。
3. **不做的动作**：不引入「把热更新做成可插拔模块」这种额外抽象——多一层间接就多一处出错的地方，而 1.1.1 的热更新规模不值得。

**回退不彻底的风险点**：`config.yml` 的 `hotfix:` 段在老服主的磁盘配置里会留下（属正常，服主可删）；`hotfix-keys.txt` 会留在数据目录（属正常，无害）；网页面板的 `hotfixes` 字段会消失（回到 1.1.0 的形态，与旧消费者兼容）。

---

## 10. 需要拍板的点

1. **档位选哪个**：推荐 `balanced`（签名必填 + 代码补丁允许 + `console:` 白名单 + `cmd-as:` 默认关 + 自动加载默认关）。若服主不需要热修代码 bug，可选 `strict`；只有在纯测试机上才建议 `permissive`。
2. **代码补丁（`module` + `.class`）要不要留**：留 = 热更新能救急修线上 bug，但签名私钥泄露 = 整服接管；不留 = 机制只剩「改数值」，不如直接改 `config.yml` + `/lb reload`。本设计的推荐是「留，但必须签名，且 Custom 版禁用」。
3. **`console:` 白名单的宽窄**：本设计给的是 5 条（say / time set / weather / difficulty / gamerule）。更宽（放开 `title`、`tellraw`）会让「一次广播」也能塞 clickEvent，收益小风险大；更窄（只留 say）则失去「临时改时间天气」这个最常见的救急场景。
4. **`cmd-as:` 是否保留为隐藏开关**：本设计默认取消，保留一个「只允许 `/lb` 白名单子命令 + 目标必须 OP」的隐藏开关。是否连隐藏开关都不要，是服主的取舍。

---

## 附：本文引用的取证位置

| 事实 | 取证命令 |
| --- | --- |
| 原始热更新实现（848 行） | `git show 794ae03^:src/main/java/com/litebrawl/hotfix/HotfixLoader.java` |
| 原始接口 | `git show 794ae03^:src/main/java/com/litebrawl/hotfix/HotfixModule.java` |
| 原始测试 | `git show 794ae03^:src/test/java/com/litebrawl/hotfix/HotfixPathTest.java` |
| 原始示例 | `git show 794ae03^:tools/hotfix-src/hotfix.yml` |
| 移除改动的全部落点 | `git show 794ae03 --stat`（14 个文件） |
| 审计 V1 原文 | `AUDIT-REPORT.md:41-73` |
| Custom 版 bin 机制 | `.worktrees/release-1.1.0-custom/src/main/java/com/litebrawl/boot/*`、`docs/custom-bin.md` |
| i18n 语言加载 | `.worktrees/i18n-merge/src/main/java/com/litebrawl/chat/LanguageService.java:179-191`、`LiteBrawlPlugin.java:432-443` |
| 网页可编辑文件白名单 | `.worktrees/i18n-merge/src/main/java/com/litebrawl/web/WebConfigServer.java:112-115` |
