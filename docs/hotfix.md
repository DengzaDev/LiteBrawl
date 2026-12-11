# 热更新（Hotfix）使用手册

> 面向服主。1.1.1 起恢复热更新机制，但**默认关闭**，而且补上了原版没有的安全闸门。
> 动手之前请把这一页读完——**加载热更新 ≈ 给服务器装插件**。

---

## 0. 一句话版

- 热更新是「把一个 `.hotfix` 包（本质是 zip）丢进 `plugins/LiteBrawl/HotFix/`，用它临时改配置、
  发通知、紧急热修代码」，不用重启服务器。
- **默认关闭**（`hotfix.enabled: false`）。不配置就等于没有这个功能，行为和 1.1.0 完全一样：
  更新只能停服 → 换 jar → 起服。
- 要用就先做两件事：① 放好公钥 `plugins/LiteBrawl/hotfix-keys.txt`；② 把 `hotfix.enabled` 改成 `true`。
- 然后用 `/lb hotfix load <文件名>` 手动加载。**先别开自动加载**，手动试几次再考虑
  `hotfix.load-on-start: true`。

---

## 1. 补丁目录与投放方式

| 项 | 值 |
| --- | --- |
| 补丁目录 | `plugins/LiteBrawl/HotFix/`（**固定不可配置**） |
| 认哪些文件 | 只认**直属**的 `*.hotfix`（zip 格式），子目录里的、别的扩展名都不认 |
| 符号链接 | 直接拒绝（symlink / Windows 目录联接指向目录外一律无效） |
| 目录逃逸 | 用真实路径比较，逃出目录的一律拒绝 |

投放方式只有一种：**把文件放进目录**。网页面板**不提供上传**（面板能改 `config.yml`，
再加一个上传等于把「网页 token 泄露」升级成「远程执行代码」）。

---

## 2. 生成密钥与签名

### 2.1 为什么需要签名

补丁包能改你的配置、跑命令，带 `.class` 的包还能执行任意 Java 代码。
签名用来回答一个问题：**这个包是不是我发的**。
私钥只在你手上，服务器里只放公钥。

用的是 **Ed25519**（JDK 15+ 原生支持，插件不引入任何额外依赖），签名 64 字节。

### 2.2 生成密钥对（开发机执行，私钥绝不进服务器）

```bash
# 在插件仓库根目录先编译一遍（摘要实现要跟插件完全一致）
mvn -o -B compile

java --class-path target/classes tools/hotfix-sign/HotfixSigner.java keygen lb-signing
```

产出三个东西：

| 文件 | 内容 | 去哪 |
| --- | --- | --- |
| `lb-signing.key` | 私钥（PEM / PKCS#8） | **只留在开发机**，绝不进服务器 |
| `lb-signing.pub` | 公钥（一行 base64） | 贴进 `plugins/LiteBrawl/hotfix-keys.txt` |
| 终端输出 | 指纹，形如 `ed25519:a1b2c3d4e5f60718` | 记下来，方便核对服务器日志里是谁签的 |

公钥也可以用 openssl 生成，两者等价：

```bash
openssl genpkey -algorithm ED25519 -out lb-signing.key
openssl pkey -in lb-signing.key -pubout -out lb-signing.pub   # 去掉 PEM 头尾就是 base64
```

### 2.3 放公钥

把 `lb-signing.pub` 里的 base64 整行复制到 `plugins/LiteBrawl/hotfix-keys.txt`：

```
MCowBQYDK2VwAyEAxAZQKEWWXLIFxTsR7dzzMq13eYp0ULDyyUbM9WVBngU=
```

- 一行一个公钥；**可以放多个**，任意一个验过即可（轮换密钥时新旧公钥并存）。
- 这个文件**不在网页面板的可编辑白名单里**。公钥不要放进 `config.yml`——
  `config.yml` 网页能改，公钥放进去等于把「网页写权限」变成「签名权限」。
- 公钥文件里有一行格式不对的，只忽略那一行并告警，不影响其它公钥。

### 2.4 打包与签名

```bash
cd tools/hotfix-src
zip -q -r example.hotfix hotfix.yml     # 根目录必须有 hotfix.yml
java --class-path ../../target/classes ../hotfix-sign/HotfixSigner.java \
     sign example.hotfix ../lb-signing.key
```

签名工具会把 `hotfix.sig` 写进包里。也可以先 `inspect` 看一眼：

```bash
java --class-path target/classes tools/hotfix-sign/HotfixSigner.java inspect example.hotfix
java --class-path target/classes tools/hotfix-sign/HotfixSigner.java verify example.hotfix lb-signing.pub
```

> **摘要只有一份实现**：签名工具直接调用插件里的 `HotfixDigest`
> （`--class-path target/classes`），所以「工具算的摘要」和「插件算的摘要」
> 永远一模一样。这是这套机制最容易翻车的地方，别自己另写一份。

---

## 3. 补丁包长什么样

```
example.hotfix            (zip)
├── hotfix.yml               必需，manifest
├── hotfix.sig               必需（strict / balanced 档），64 字节 Ed25519 签名
└── classes/                 可选，只有代码补丁才带
    └── com/example/MyPatch.class
```

`hotfix.yml` 字段：

```yaml
id: balance-tweak            # 补丁 id，卸载 / 重载按它定位
api: 2                       # manifest 格式版本（沿用 v2，不升版）
description: 示例补丁
enabled: true                # false = 跳过这个补丁
requires: "1.1"              # 主版本号匹配才加载
load-after: [other-id]       # 依赖：这些补丁必须先加载
kind: rules                  # rules（仅声明式）| code（含 .class）；不写就按包里有没有 .class 推断
rules:                       # 覆盖 config.yml 的键（只在内存里生效，不落库）
  bounty.base: "+15"         # 在现值上加 15
  bounty.per-kill: "+5"
  kit.arrow-regen-seconds: 3 # 直接覆盖
  some.key: remove           # 删掉这个键
  spawn.lethal-blocks+: [ SLIME_BLOCK ]   # 列表追加（键名以 + 结尾）
actions:                     # 加载后执行一次
  - "broadcast:<gold>[热更新]</gold> <gray>平衡性调整已生效</gray>"
module: com.example.MyPatch  # 仅 kind: code 时可用
auto-disable-after: 3600     # 秒；到时自动卸载并还原配置
```

规则值的四种写法：`key: 10`（覆盖）、`key: "+10"`（加）、`key: "-5"`（减）、`key: remove`（删）。

> `kind: rules` 却带 `.class` → **整包拒绝**（不许用声明骗过检查）。

---

## 4. 三个档位怎么选

档位是**运行时配置项**：改 `config.yml` 的 `hotfix.level` 之后执行 `/lb reload` 立刻生效，
不用发新 jar。已经加载的补丁不会被卸掉，它们的配置覆盖会在 `/lb reload` 之后被**重放**一遍
（见 §7 的说明），不会出现「界面说还开着、实际已经失效」。

| | `strict` | `balanced`（**默认，推荐**） | `permissive` |
| --- | --- | --- | --- |
| 要签名 | 必须 | 必须 | 不要求 |
| 代码补丁（`.class`） | 禁止 | 允许（要签名） | 允许 |
| `console:` 动作 | 全禁 | 只允许 5 条白名单命令 | 全开 |
| `cmd-as:` 动作 | 全禁 | 默认关；开了也只限 LiteBrawl 自己的子命令 | 全开 |
| 攻击面 | 近似为零（只有插件自己的代码） | 签名私钥泄露 = 整服接管 | 等于「任何能往 HotFix/ 写文件的人能执行任意代码」 |

**什么时候选哪个**

- `balanced`：**默认就用它**。保留了「签名的包能热修线上代码 bug」这条唯一的救急通道。
- `strict`：你不需要热修代码（只想临时改数值），或者不放心签名私钥放在开发机上。
- `permissive`：**只在纯测试机上用**，且补丁目录只有服主自己能写。生产服别用。

配置里写：

```yaml
hotfix:
  enabled: true
  load-on-start: false
  level: balanced
```

---

## 5. 动作白名单（balanced 档）

### 5.1 通知类动作：三个档位都允许

| 动作 | 格式 |
| --- | --- |
| `broadcast:` | `broadcast:<MiniMessage>` 全服广播 |
| `title:` | `title:<主标题>\|<副标题>` 全服标题 |
| `sound:` | `sound:<SOUND_NAME>` 全服音效 |
| `msg:` | `msg:<玩家名\|all>:<文本>` 私聊 / 全服无前缀 |
| `actionbar:` | `actionbar:<文本>` 动作栏 |
| `delay:` | `delay:<秒>:<另一个动作>` 延迟执行 |

> **`delay:` 的内层动作同样要过白名单**（原版没有这道闸，`delay:5:console:op xxx`
> 能把整个动作面绕过去）。补丁里的通知文本是**单语**的（不走语言文件），
> 多语言服上要么给每种语言各发一条，要么用 `msg:` 逐玩家发。

### 5.2 `console:` 动作：balanced 档只允许这 5 条

| 命令 | 允许的参数形态 |
| --- | --- |
| `say` | 任意文本 |
| `time set` | 仅 `day` / `night` / `noon` / `midnight`（**不接受 `time set 1000`**） |
| `weather` | 仅 `clear` / `rain` / `thunder` |
| `difficulty` | 仅 `peaceful` / `easy` / `normal` / `hard` |
| `gamerule` | 仅 `doDaylightCycle` `doWeatherCycle` `doFireTick` `mobGriefing` `doMobSpawning` `naturalRegeneration` `keepInventory` `showDeathMessages` `doImmediateRespawn` `announceAdvancements` `doTileDrops` `doMobLoot` + `true`/`false`/数值 |

匹配规则：命令按空格分词后，前 N 个词必须与白名单条目**逐词相等**，再按上表校验参数形态。

**明确不在白名单里**（写了整包被拒，日志会点名是哪条动作）：
`op` `deop` `stop` `reload` `execute` `function` `summon` `setblock` `fill` `clone`
`tp` `teleport` `clear` `kill` `give` `whitelist` `ban` `pardon` `ban-ip` `kick`
`tellraw` `title` `scoreboard` `tag` `spawnpoint` `ride` `mount` `dismount`
`spreadplayers` `tick`

排除理由分三类：
1. **能提权或能执行命令**：`op` `deop` `execute` `function` `tellraw`（clickEvent 跑命令）
   `title`（clickEvent）`ride` `mount`。
2. **能改玩家资产或把玩家踢下线**：`clear` `give` `kill` `kick` `tp` `teleport`
   `whitelist` `ban` `pardon`。管理动作应该走 `/lb` 的正式命令，那些有权限校验和审计日志。
3. **与本插件无关且能改世界**：`setblock` `fill` `clone` `summon` `scoreboard` `tag`
   `spawnpoint` `spreadplayers` `tick`。

> 通知类动作里的 **MiniMessage 点击事件会被剥掉**：`<click:run_command:'/op x'>`
> 这类东西一律无效——否则一条「点我领奖」的广播就能让点的人替补丁跑命令，
> 等于绕过整套白名单。

### 5.3 `cmd-as:` 动作：默认禁止

原版的 `cmd-as:<玩家>:<命令>` 会以玩家身份执行命令。虽然用的是玩家自己的权限，
但它把「以玩家身份触发第三方插件的业务逻辑」变成了补丁能力。

要开必须显式配置：

```yaml
hotfix:
  allow-player-commands: true
```

即使打开也只允许 LiteBrawl 自己的白名单子命令、且**不允许带额外参数**、目标必须是 OP：

```
lb reload   lb status   lb boost   lb coins   lb exp   lb backup   maps list   maps select
```

（`lb coins give <玩家> <数量>` 这类改玩家资产的写法、`lb boost start` 这类改倍率的写法
都被挡在外面。）

**推荐做法：不开。** 需要这类能力时写进正式功能（`/lb` 的子命令），那有权限校验、有日志。

---

## 6. 规则覆盖能改什么、不能改什么

`rules` 直接改内存里的 config（**不落库**，重启后靠 `load-on-start` 或手动 load 重新加载）。

| 分类 | 规则 | 命中后 |
| --- | --- | --- |
| **永远禁止**（任何档位） | `web.` `storage.` `hotfix.` `backup.` `proxy.` | **整个补丁被拒绝**，日志点名是哪个键 |
| **高影响**（放行 + WARNING） | `protection.` `combat.` `world.` `bots.` `language.` `anti-farm.` | 放行，但控制台打一条 WARNING，`/lb hotfix info` 里标出来 |
| **其余段**（默认允许） | `bounty.` `kit.` `kit-layouts.` `spawn.` `rules.` `rewards.` `rotation.` `level.` `display.` `chat.` `shop.` `boards.` `scoreboard.` `tab.` `killstreak.` `respawn.` `settlement.` `spectate.` `team.` `lobby-items.` `boost.` `cosmetics.` `prefix` `start-item.` | 放行 |

判定**逐个键**判，不是整包判。但只要有一个键命中禁止前缀，**整个补丁都会被拒绝**
（不是静默跳过那一条）——否则服主以为补丁生效了，实际上有一半没生效。

前缀表可以自己改（`hotfix.rule-deny-prefixes` / `hotfix.rule-warn-prefixes`）。

---

## 7. 命令

全部需要 `litebrawl.hotfix` 权限节点（默认 op）。这个节点**独立于 `litebrawl.admin`**：
可以把 `litebrawl.admin` 给运营，但不给 `litebrawl.hotfix`。

| 命令 | 作用 |
| --- | --- |
| `/lb hotfix list` | 列出已加载的补丁（id、描述、规则数、是否含模块） |
| `/lb hotfix info <id>` | 详情：来源文件、加载时间、覆盖的每个键、命中的高影响键 |
| `/lb hotfix check <file>` | **只校验不加载**：结构、api、requires、验签结果、动作白名单、规则键判定 |
| `/lb hotfix load <file>` | 加载一个补丁 |
| `/lb hotfix reload <id>` | 卸载后重新加载同一个文件 |
| `/lb hotfix reloadall` | 重新加载全部 |
| `/lb hotfix unload <id>` | 卸载并**还原**被覆盖的配置 |
| `/lb hotfix export <id>` | 把当前覆盖导出成新的 `.hotfix`（固化调好的数值） |
| `/lb hotfix policy` | **显示当前档位与全部生效的白名单**（动手前先看这个） |
| `/lb hotfix keys` | 显示已配置的公钥指纹 |

> `check` 与 `load` 建议配对用：先 `check` 看结果，确认没问题再 `load`。

### `/lb reload` 与热更新的关系（重要）

`/lb reload` 会**重读磁盘上的 `config.yml`**（`reloadConfig()` 把内存里的配置对象整个换成
一个新实例）。这一步之后，加载器会按**加载顺序**把已加载补丁的覆盖重新写回去，并重建运行时：

1. 同一个键被多个补丁覆盖时，栈顶（最后加载的那个）生效；
2. `unload` 一个补丁只会撤掉它自己那一层：别的补丁还压着同一个键，写回的是**它们**的值；
   没有别人压着了，才还原成「磁盘上 reload 进来的值」；
3. `/lb reload` 的命令回执会额外告诉你重放了几个补丁、几项覆盖；控制台打印
   `[热更新] 重读配置后已重放 N 项补丁覆盖`。

也就是说：**reload 之后补丁仍然是生效的**，`/lb hotfix list`、`/lb hotfix info`、
网页面板报的状态与内存里的实际值一致。反过来说，如果你 reload 之后想让补丁彻底消失，
要显式 `/lb hotfix unload <id>`。

---

## 8. 常见拒绝原因与日志怎么读

控制台日志统一前缀 `[热更新]`。每次加载 / 拒绝 / 卸载都有一行。

| 日志 | 意思 | 怎么办 |
| --- | --- | --- |
| `拒绝加载 xxx：签名校验失败（已试 N 个公钥，均不匹配）` | 包被改过，或公钥不是签这个包的那把 | 重新签名；确认 `hotfix-keys.txt` 里是签发方公钥 |
| `拒绝加载 xxx：缺少 hotfix.sig` | 没签名 | 用 `HotfixSigner sign` 签一下 |
| `热更新已启用但没有配置任何公钥，热更新不可用` | 没放公钥 | 放 `hotfix-keys.txt` |
| `拒绝加载 xxx：压缩包条目里有 .. 路径穿越` | 包里有越界路径 | 这个包有问题，别用 |
| `拒绝加载 xxx：压缩包里有重名条目` | zip 走私 | 这个包有问题，别用 |
| `拒绝加载 xxx：规则键 web.token 命中永远禁止的前缀` | 想改被禁的键 | 换个键；改 `rule-deny-prefixes` 要想清楚 |
| `拒绝加载 xxx：console 动作不在白名单内: op someone` | 用了白名单外的命令 | 换命令，或自己改白名单（只能收窄，不能放宽） |
| `拒绝加载 xxx：delay 的内层动作不合法` | delay 里套了非法动作 | 内层动作也要合规 |
| 模块初始化失败，已回滚配置: ... | 模块的 `enable()` 抛异常 | 配置已自动还原、模块已 `disable()`、ClassLoader 已关闭；改模块再来 |
| `包里的 class 文件实际解压后共 N 字节，超过上限` | 上限按**真实解压**字节数算（不信包里声明的尺寸） | 缩小 class，或调 `hotfix.max-class-bytes` |
| `本档位（STRICT）不允许代码补丁：包内含有 .class 文件` | strict 档不许跑代码 | 去掉 `.class`，或换档位 |

**原则：热更新失败永远不让服务器起不来。** 补丁坏了只是这个补丁不生效，服务器照常跑。

---

## 9. 老补丁怎么办

1.1.0 之前的补丁**没有** `hotfix.sig`：

- `strict` / `balanced` 档 → **拒绝加载**，日志说明「未签名」。
  用 `HotfixSigner` 重新签一次即可（manifest 格式没变，`api` 还是 2）。
- `permissive` 档 → 照旧能加载。

老补丁里的 `console:op xxx` 之类，在 balanced 档下会**整包被拒**（日志点名是哪条动作）。
老补丁里含 `.class` 的，balanced 档需要签名。

老 `config.yml` 里的 `hotfix.auto-load` 键**已被忽略**（新键是 `hotfix.load-on-start`）。
沿用旧键名的话，老服主升级后自动加载会被意外打开——所以这里专门换了名字。
启动时检测到老键会打一条 WARNING，键留着不报错，服主可以自己删。

老 `HotFix/` 目录**不会被自动删除**，只提示：「目录里有 N 个旧补丁，本版本要求签名，
这些补丁不会被加载；如仍要使用请用 `HotfixSigner` 重新签名，否则可以删掉整个目录」。

---

## 10. 已知限制

- **语言文件不需要热更新**。`lang/*.yml` 改完执行 `/lb reload` 就生效（每次 reload 都会重读
  磁盘上的 `lang/` 目录）。把语言文件塞进热更新会平白造出第二套文案生效顺序。
- **`language.default` 可以被覆盖**（它在 config 里），会立刻改变全息排行榜与 NPC 名用的语言
  （这两类固定用服务器默认语言）。它在高影响段里，会打 WARNING。
- **旧的 config 文案键覆盖不生效**：那些键已经被搬进语言文件了，热更新再覆盖它们，
  文案不会跟着变（`catalog` 已经从语言文件取）。
- **补丁里的通知动作是单语的**（不走语言文件）。
- **类不能卸载**：热更新只能加载**新类名**的模块，不能替换已经加载过的类
  （JVM 限制）。`unload` 只能还原配置。
- **Custom 版只提供 L1 声明式热更新**：含 `.class` 的代码补丁在 Custom 版一律禁用
  （Custom 的 `bin/` 已经是「改代码」那条路，两套并存服主会分不清）。
- **热更新改不了 `custom-bin.*` 那一段的效果**（Custom 的 boot 层在核心 `onEnable` 之前就
  读完了配置）。

---

## 11. 安全边界（务必理解）

- **信任边界**：能往 `plugins/LiteBrawl/` 写文件的人，就是能加载补丁的人。
  机制防不住「服主自己的账号被偷」，只能保证「偷来的文件不带签名就进不来」。
- **签名私钥泄露 = 整服接管**（balanced 档）。私钥放开发机，别放服务器，别进仓库。
- **`permissive` 档等于「任何能写 HotFix/ 的人能执行任意代码」**：面板的文件管理、
  备份还原、SFTP 弱口令、误放的整合包，都算。
- **补丁目录里的文件权限**（Linux/macOS）：要求属主是运行用户、group / other 不可写；
  Windows 跳过（ACL 语义不同），改由「目录必须在数据目录内 + 拒绝链接」兜底。

---

## 12. 常见流程

**临时活动加成（最常见）**

```bash
# 1. 改补丁
vim work/hotfix.yml          # rules 里改数值
# 2. 打包 + 签名
cd work && zip -q -r event.hotfix hotfix.yml
java --class-path /path/to/plugin/target/classes /path/to/plugin/tools/hotfix-sign/HotfixSigner.java \
     sign event.hotfix /path/to/lb-signing.key
# 3. 投放
cp event.hotfix /path/to/server/plugins/LiteBrawl/HotFix/
# 4. 校验（不加载）
#    游戏内：/lb hotfix check event.hotfix
# 5. 加载
#    游戏内：/lb hotfix load event.hotfix
# 6. 活动结束
#    游戏内：/lb hotfix unload event-balance     （配置自动还原）
```

**紧急热修代码（只有 balanced / permissive 档可以）**

1. 写一个新的类名（**不能**复用已经加载过的类名）；
2. 实现 `com.litebrawl.hotfix.HotfixModule`（`enable` 抛异常会让整包回滚）；
3. 把 `.class` 放进包里 `classes/` 下，`hotfix.yml` 写 `module: 你的类名`；
4. 签名 → 投放 → `check` → `load`。

---

## 13. 排障

| 现象 | 排查 |
| --- | --- |
| `/lb hotfix` 回「热更新未启用」 | `config.yml` 的 `hotfix.enabled` 还是 false，改完要 `/lb reload` |
| 改了 `hotfix.level` 没反应 | 改完要 `/lb reload`；然后 `/lb hotfix policy` 看当前档位 |
| 加载成功但数值没变 | 看 `/lb hotfix info <id>` 里覆盖了哪些键；键名写错的话会覆盖到别的键上 |
| `/lb reload` 之后补丁还在生效吗 | 在。reload 会按加载顺序重放覆盖，回执与日志都会写明重放了几项 |
| 两个补丁改了同一个键 | 后加载的生效；`unload` 一个只撤它那层，另一个的值会被写回 |
| 加载成功但下次重启失效 | 热更新只改内存里的 config，不落库（这是有意的） |
| 补丁里的 `console:` 不执行 | 白名单外的命令会被**整包拒绝**，不是忽略——查日志 |
| 找不到补丁文件 | 只认 `HotFix/` **直属**的 `*.hotfix`；扩展名可以省略（自动补 `.hotfix`） |
