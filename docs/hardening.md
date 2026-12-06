# 数据与写路径加固（N1 / N2 / N13 / N6 / N9）

分支 `feat/hardening`（基线 `feat/core-loop` @ `3751973`），工作树 `.worktrees/hardening`。
问题编号对应第二轮排查（任务 `mvs_9c3957ed2fb540f284489fb07a57f3a8` 的回复）里的 N1–N14：
本批修 N1（高）、N2（高）、N13（中，与 N2 同片代码）、N6（中）、N9（中）；N3/N4/N5/N7/N8/N10/N11/N12/N14 未动。

`docs/` 之外没有改任何文件；`hotfix/`、`pom.xml` 依赖版本未动；没有 push、没有建远端分支。

## 0. 结论速览

| 编号 | 状态 | 落点（文件:行号） | 验证 |
|---|---|---|---|
| N1 | 已修（含网页旁路） | `data/FindResult.java:9`、`data/Storage.java:18`、`data/SqlStorage.java:337`/`:355`/`:383`、`data/ProfileService.java:78`/`:100`/`:115`、`web/WebConfigServer.java:1170`/`:1197`/`:1212` | `ProfileLoadFailureTest`（8）、`WebProfileSaveGuardTest`（2） |
| N2 | 已修（4 个子项全做） | `data/Profile.java:31`/`:39`/`:439`/`:451`/`:476`/`:511`、`data/SqlStorage.java:122`/`:383`/`:445`/`:472`、`shop/ShopService.java:383` | `PendingItemsLimitTest`（6）、`SqlStorageMigrationTest` +4 |
| N13 | 已修 | `shop/ShopService.java:196`/`:236`、`shop/PendingDelivery.java:34`、`data/Profile.java:476` | `PendingDeliveryTest`（4） |
| N6 | 已修 | `web/WebConfigServer.java:1377`/`:1417`/`:1480`/`:1500`/`:1560`/`:1574`、`Settings.java:1408`、`config.yml:625`/`:629` | `WebOriginCheckTest`（9） |
| N9 | 已修 | `web/WebConfigServer.java:573`/`:599`/`:710`/`:857` | `WebAtomicWriteTest`（5） |

`mvn -o test`：`Tests run: 123, Failures: 0, Errors: 0, Skipped: 0` / `BUILD SUCCESS`。
`mvn -o package`：`BUILD SUCCESS`，产物 `target/LiteBrawl-1.0.4-Release.jar`（18.05 MB，已 shade）。

---

## 1. N1 读库失败被当成"新玩家"，占位档案被授权写库

### 问题

数据库闪断一次（MySQL 瞬时不可用、连接被 `wait_timeout` 掐断后重连失败、网络抖动），
玩家进服时看到的是一份全 0 档案，而且这份档案被**确认**为"正确值"并允许写库，
于是下一次自动存档把真实余额、经验、击杀/死亡、已买外观、个人设置、`pending_items` 一起覆盖成空。
日志里只有一条 warning，管理员几乎不可能把"玩家投诉钱没了"关联到一次数据库抖动。

### 根因

`Optional<Profile>` 把两种必须相反处理的情况压成了同一个 `empty`：

- 原 `SqlStorage.find` 的 `catch (SQLException) → Optional.empty()`（旧 `SqlStorage.java:331-334`）；
- 原 `ProfileService.load` 把 `empty` 读成"库里没有这行 → 当前 0 就是正确值"并 `markHydrated()`（旧 `ProfileService.java:66-69`）。

`markHydrated()` 之后 `hydrated=true, dirty=false`，但紧接着 `profile.setName(...)` 的 `touch()`
又把 `dirty` 置真，`startAutoSave` 在下一个周期（默认 300 秒）就把全 0 快照写进库。

顺带的旁路：网页侧离线保存玩家档案走 `plugin.storage().save(profile)`，
完全绕过 `ProfileService.save` 的 `isHydrated` 守卫，N1 只堵了一半。

### 改法

1. **三态返回值**：新增 `FindResult`（`Found` / `Missing` / `Failed`），`Storage.find` 返回它；
   `SQLException` 一律映射成 `Failed`，`Missing` 只用于"这条 SQL 跑成功了但没有这一行"。
2. **载入判据集中一处**：`ProfileService.applyFindResult(placeholder, result)` 是唯一的决策点：
   `Found` → `hydrateFrom`；`Missing` → `markHydrated()`；`Failed` → 返回 false。
3. **失败保持未载入 + 冷却重试 + 可见提示**：`onLoadFailed` 只记一条**限频**日志（15 秒一次/玩家）
   并给在线玩家发一句"数据加载失败，正在重试"；同时写 `retryAfter[uuid] = now + 5s`，
   `get()` 每次未载入都会调 `loadAsync`，冷却期内直接跳过、到点自动重试。
   （无限流的话，侧边栏每秒一次 `get()` 会把一个挂掉的库刷成重试风暴。）
4. **存档层最后一道闸**：`SqlStorage.save` 对 `!isHydrated` 直接拒绝并记日志，
   这样以后新增任何调用点都绕不过去。
5. **收掉网页旁路**：`WebConfigServer.saveProfile` 先过 `saveableProfile`（与上面同一条判据），
   未载入时回 503、不写库；`profileOf` 也区分三态，`Failed` 时返回 null 并记日志，
   不再把"读失败"包装成一份可用于保存的档案。

### 三态设计

`data/FindResult.java:9-28`：

```java
public sealed interface FindResult {
    record Found(Profile profile) implements FindResult { }   // 有这行，档案已灌满
    record Missing() implements FindResult { }                // 语句成功、无此行 → 允许当作新玩家
    record Failed(String reason, Throwable cause) implements FindResult { } // 读失败 → 必须保持未载入
}
```

决策表（`ProfileService.applyFindResult`，`data/ProfileService.java:100`）：

| 结果 | 档案动作 | 允许写库 | 调用方后续 |
|---|---|---|---|
| `Found` | `hydrateFrom(found.profile())` | 是 | 正常流程 |
| `Missing` | `markHydrated()`（0 就是正确值） | 是 | 正常流程 |
| `Failed` | 什么都不做 | **否** | 记日志 + 提示 + 5 秒后重试 |

失败路径的日志形如：

```
玩家数据加载失败 (Steve/xxxxxxxx-...): 无法连接数据库: Communications link failure
—— 已保持未载入，不会用 0 覆盖库里的数据，5 秒后重试
```

### 落点

- `data/FindResult.java:9`（新文件，三态）
- `data/Storage.java:18`（`FindResult find`）、`:26`（`boolean save`）
- `data/SqlStorage.java:337`（`find` 拆出连接失败 → `Failed`）、`:355`（`findIn` 静态化：行映射 + `SQLException → Failed`）
- `data/ProfileService.java:78`（`load`）、`:100`（`applyFindResult`）、`:115`（`onLoadFailed`）、`:165`（`save` 返回 boolean）
- `web/WebConfigServer.java:1170`（`profileOf` 三态）、`:1197`（`saveProfile` 守卫）、`:1212`（`saveableProfile`）

### 验证方式

`ProfileLoadFailureTest`：

- `findReturnsFoundWithAllColumns`：真 SQLite，逐列断言（含 `pending_items`、`quiver_bonus`、`hydrated`）；
- `findReturnsMissingForUnknownUuid`：`Missing`；
- `findReturnsFailedOnBrokenTable`：`DROP TABLE` 后必须是 `Failed`，**断言不能退化成 `Missing`**；
- `failedResultDoesNotHydrate` / `failedResultKeepsExistingData`：`applyFindResult` 返回 false、`isHydrated()` 仍为 false、已有余额不被清；
- `foundResultHydrates` / `missingResultHydrates` / `statesAreDistinct`。

`WebProfileSaveGuardTest`：`saveableProfile(未载入)` = false（含 null），`MarkHydrated` 后 = true；`Found` 包装的档案 = true。

### 兼容性

`Storage` 是内部接口，只有 `SqlStorage` 一个实现，调用点只有 `ProfileService.load` 与
`WebConfigServer.profileOf`（两处都已改）。没有数据模型变化，不需要迁移。

---

## 2. N2 `pending_items` 无上限 + `VARCHAR(4096)`

### 问题

玩家在大厅反复买普通道具、不先进战场消耗，队列攒到约 100 件（一件编码 39–45 字节）就超过列长。
MySQL 8 默认 `sql_mode` 含 `STRICT_TRANS_TABLES`，超长会让**整行** INSERT/UPDATE 失败：
硬币、经验、击杀一起不落库，而且 `markSaved` 不被调用 → `dirty` 永久为真 → 每次自动存档都重试、都失败。
非严格模式下则是静默截断，最末一件被切成非法编码，`decodePending` 跳过它 → 玩家付了钱拿不到货。

### 根因

写入侧没有上限（`addPendingItem`）、列类型是定长 `VARCHAR(4096)`、序列化用 `String.join(";")` 不做容量检查。

### 改法（四个子项）

1. **硬上限 64**：`Profile.MAX_PENDING_ITEMS`；`addPendingItem` 改成返回 boolean，满了返回 false。
   `ShopService.purchase` 在**扣款之前**检查（`ShopService.java:383`），命中就提示
   "背包里的待发放道具太多了（64 件）· 先进战场消耗一下再来买"并返回 false；
   扣款后 `addPendingItem` 仍失败（并发/回滚的极端情况）时把硬币加回去并退回本局结算，绝不吞币。
2. **列类型放宽**：`pending_items` 改为 `TEXT`（SQLite 与新库的建表语句同样用 TEXT），
   MySQL 老库用 `ALTER TABLE ... MODIFY COLUMN pending_items TEXT NULL` 原地放宽 —— 见下一节。
3. **按字节截断**：`serializePendingItemsLocked`（`Profile.java:511`）按 UTF-8 字节累加到
   `MAX_PENDING_ITEMS_BYTES = 60_000` 为止，**只在件边界切**；丢弃件数通过
   `Profile.Snapshot.droppedPendingItems` 交给保存方，由 `SqlStorage.save` 打一条 warning。
   从尾部丢：保留的是队首那些件（玩家最早买的），顺序不乱。
4. **单字段降级保存**：`SqlStorage.save` 整行失败时退到 `numericInsertSql`（`SqlStorage.java:472`），
   只写 `uuid/name/coins/experience/kills/deaths/assists/updated_at`，并 warn"这轮文本列未落库"。
   降级保存**不清 dirty**，下一轮自动存档仍会重试完整整行 —— 收益先保住，文本列继续尝试。

### 列变更与迁移（含方言差异）

迁移语句统一由 `SqlStorage.schemaStatements(table, mysql)`（`SqlStorage.java:122`）产出，
每次 `init()` 逐条执行、逐条吞掉 `SQLException`（列已存在 / 类型已正确）：

| 方言 | 建表时的列定义 | 老库补列 / 放宽 | 幂等性 |
|---|---|---|---|
| SQLite | `pending_items TEXT NOT NULL DEFAULT ''` | 只有 `ADD COLUMN`：SQLite 不强制长度，老库的 `VARCHAR(4096)` 本来就不截断，**不发任何类型变更语句**（SQLite 没有 `MODIFY COLUMN`，硬要改就得重建表 + 搬数据） | `ADD COLUMN` 重复执行只会因"列已存在"失败，由调用方吞掉 |
| MySQL | `pending_items TEXT NULL` | `ADD COLUMN`（新库）+ `ALTER TABLE ... MODIFY COLUMN pending_items TEXT NULL`（老库） | `MODIFY` 到同一个定义重复执行结果相同，天然幂等；不需要清库、不需要重建表 |

两个刻意的选择，理由都写在代码注释里（`SqlStorage.java:118-128`）：

- **MySQL 的 TEXT 不能带非 NULL 默认值**，所以不能沿用 `NOT NULL DEFAULT ''`；
- **保持可空（`TEXT NULL`）而不是 `TEXT NOT NULL`**：降级保存那条 INSERT 只写数值列，
  如果 `pending_items` 是 `NOT NULL` 且无默认值，严格模式下会报 `1364 Field 'pending_items' doesn't have a default value`，
  降级路径就白做了。完整保存永远显式写这一列，所以可空不影响一致性；读到 `NULL` 时
  `loadPendingItems(null)` 按空队列处理。

历史数据完全不动：`ALTER` 只改列类型/可空性，不触碰任何行；老库的 `VARCHAR` 值原样保留。
SQLite 的列声明仍是 `VARCHAR(4096)` 的旧库也不受影响（SQLite 忽略长度），
只有新建的库会写成 `TEXT` —— 这是有意的取舍：SQLite 上重建表（`CREATE new; INSERT SELECT; DROP; RENAME`）
的风险远大于收益。

### 落点

- `data/Profile.java:31`（`MAX_PENDING_ITEMS = 64`）、`:39`（`MAX_PENDING_ITEMS_BYTES = 60_000`）、
  `:439`（`addPendingItem` 返回 boolean + 拒绝）、`:451`（`pendingItemsFull`）、`:476`（回滚用 `restorePendingItems`）、
  `:511`（按整件 + 字节上限序列化，`Snapshot.droppedPendingItems`）
- `data/SqlStorage.java:122`（方言化 schema）、`:383`（`save` 返回 boolean + 丢弃告警）、`:445`（`saveNumbersOnly`）、`:472`（`numericInsertSql`）
- `shop/ShopService.java:383`（购买前拦截）、扣款后失败退款分支
- `data/Storage.java:26`（`save` 返回 boolean）

### 验证方式

`PendingItemsLimitTest`（6 个）：

- 第 65 件被拒、队列长度保持 64、拒绝时不出脏；
- 64 件序列化后 ≤ 60 000 字节，且**每段编码仍是完整 6 段**（不许切半件）；
- 3000 件历史数据（绕过上限直接 `loadPendingItems`）：序列化 ≤ 60 000 字节、`droppedPendingItems > 0`、
  保留部分是队首、每段仍完整、`kept + dropped == 3000`；
- `restorePendingItems` 原样恢复顺序、回滚不受 64 上限截断（200 件全放回）。

`SqlStorageMigrationTest`（+4 个）：

- `pendingItemsColumnBecomesText`：迁移（跑两遍）后 `PRAGMA table_info` 的 `pending_items` 类型是 `TEXT`；
- `mysqlDialectWidensWithModify`：MySQL 方言才出现 `MODIFY COLUMN pending_items TEXT NULL`；
  MySQL 列表里不再有 `VARCHAR(4096)`、没有 `TEXT NOT NULL`、没有 `TEXT ... DEFAULT`；
  SQLite 列表里没有 `MODIFY COLUMN`；
- `numericFallbackSqlIsIndependentOfTextColumns`：降级语句 8 个占位符，且不引用
  `pending_items`/`cosmetics`/`settings`；
- `numericFallbackWritesNumbers`：降级语句真在 SQLite 上执行，数值落库、文本列取默认空串。

### 兼容性

老 SQLite 与 MySQL 库都能平滑升级（只加/放宽列，不删不改数据，语句可重复执行）。
唯一需要运维注意的：MySQL 的 `MODIFY COLUMN` 在大表上可能触发表重建，
建议低峰执行一次并先看 `SHOW CREATE TABLE` 的当前定义（详见第 7 节）。

---

## 3. N13 `consumePending` 实际是"先发后落库"

### 问题

文档承诺"取出 → 立即落库 → 再塞背包"，代码是 `saveAsync`（只是排队）之后立刻 decode 发放。
异步落库前进程被杀（kill -9 / OOM / 断电）→ 库里 `pending_items` 还在 → 下次进战场**重复发放**；
库当时不可写（`save` 只 warn）则每一局都重复发一遍。

### 根因

`drainPendingItems()` 修改内存后靠异步存档落地，而"发放"发生在存档**之前**（严格说是"不等存档结果"）。

### 改法

1. 抽出 `PendingDelivery.take(profile, persister)`（`shop/PendingDelivery.java:34`）：
   `peek → drain（内存清空）→ persister.save → 成功才返回 items；失败则 restorePendingItems 回滚`。
   这段是纯 Java（不依赖 Bukkit），顺序可以被单测直接钉住。
2. `ShopService.consumePending`（`:196`）不再用 `saveAsync`，改为 `persistBeforeDelivery`（`:236`）：
   把保存丢到异步线程，**主线程等它完成**（上限 5 秒），拿到"整行是否写成功"再决定发不发。
3. 未载入（`!isHydrated`）时直接跳过并记日志：既不发（可能发的是别人存档）也不清队列。

**为什么是"有界等待"而不是直接主线程 JDBC**：任务里说"进战场时一次阻塞可接受"，
但远端 MySQL 建连失败时 JDBC 会一直阻塞到操作系统 TCP 超时（可能几十秒），
那份卡顿会落在所有玩家身上。这里保留"先落库后发放"的语义，只把等待封顶在 5 秒；
超时按失败处理（不发件 + 队列放回 + warn）。

### 落点

- `shop/PendingDelivery.java:34`（`take` + `Outcome`）
- `shop/ShopService.java:196`（`consumePending`）、`:236`（`persistBeforeDelivery`，5 秒上限）
- `data/Profile.java:476`（`restorePendingItems`，回滚不按上限截断）

### 验证方式

`PendingDeliveryTest`（4 个）：

- `successDeliversAfterSave`：断言落库那一刻看到的队列是**已清空**的（顺序正确），且真的只落一次库；
- `failureRestoresQueue`：落库返回 false 时**一件都不发**，队列原样放回（顺序不变）；
- `emptyQueueDoesNotSave`：没东西可发时不白写一次库；
- `retryAfterFailureDeliversOnce`：失败一次 → 第二次成功才发 → 第三次为空（不重复）。

### 兼容性

无数据模型变化。行为变化：进战场时多一次落库等待（正常毫秒级，封顶 5 秒）；
数据库不可用时玩家会看到"商店购买的道具暂时无法发放 · 已保留"，而不是"发了但库里没清"。

---

## 4. N6 `requirePost` 的 Origin 只认回环

### 问题

`hostAllowed` 已经支持 `web.allowed-hosts`（V2），但 `requirePost` 仍然只放行
`http://127.0.0.1|localhost|[::1]|0.0.0.0` 开头的 Origin。结果是远程面板
**GET 能打开、所有写操作 403**（保存配置、切图、扫描、重载、`/api/file` 全废）。

### 根因

两处修复各按自己的假设写：V2 让 Host 校验跟着配置走，V3 的 Origin 校验写死了回环白名单，
没有在"远程访问"这个场景下联合验证过。

### 改法

`requirePost`（`WebConfigServer.java:1377`）保留 `POST` 与 `Sec-Fetch-Site` 判断，
Origin 改为调用纯函数 `originAllowed(origin, hostHeader, requestScheme, allowedHosts)`（`:1417`），
三条判据任一成立即放行：

1. Origin 的 scheme == 本次请求 scheme，且 host 与端口都与 `Host` 头相同（**同源精确匹配**）；
2. Origin 的 `host[:port]` 出现在 `web.allowed-hosts` 里（精确到端口）—— 兜底；
3. `allowed-hosts` 写的是不带端口的主机名，且 Origin 的主机名相同（端口不参与）—— 兜底。

配套细节：

- `requestScheme`（`:1560`）：默认按 `http`；只有当请求来源在 **`web.trusted-proxies`**（新增配置，默认空）
  白名单里时，才采信 `X-Forwarded-Proto` 的第一跳。**不无条件信任这个头**——它可被任何客户端伪造。
- `parseHostPort`（`:1500`）严格解析 `host[:port]`（IPv6 走 `[::1]:8787`），
  畸形串（`a.com:8787.evil.com`、`a@b:80`、`a/b:80`、`host:port`）返回 null，
  避免"去掉端口后主机名相同"这条兜底被后缀欺骗利用。
- `normalizeHost`（`:1480`）：小写 + 去 IPv6 方括号（`URI.getHost()` 给的是 `[::1]`，Host 头解析给的是 `::1`）。
- `Origin: null`（沙箱 iframe / `file://`）拒绝；没有 Origin 头（curl / 脚本）放行 —— CSRF 场景下浏览器一定会带。
- 被拒时日志带上 `Origin` 与 `Host`，并提示"远程访问请把实际访问用的域名/端口写进 web.allowed-hosts"。

### 远程场景推演（代码路径，非真连）

这台机器没有公网出口，也没有可用的域名/证书，所以下面写的是**代码路径推演 + 单测覆盖**，
不声称做过真实远程访问。

场景：`web.bind: 0.0.0.0`、`web.port: 8787`、`web.allowed-hosts: [panel.example.com]`，
管理员浏览器打开 `http://panel.example.com:8787/?token=<token>`。

| 步骤 | 代码路径 | 结果 |
|---|---|---|
| 1. 建监听 | `start()` → `HttpServer.create(new InetSocketAddress("0.0.0.0", 8787))` | 接受任意网卡 |
| 2. GET 页面 | `handleIndex`（**不带** token 校验，只回静态页） | 200，页面能打开 |
| 3. GET `/api/state?token=` | `guard` → `hostAllowed`：Host=`panel.example.com:8787` → 去端口后命中 `allowed-hosts` | 通过 → 200 |
| 4. 页面 `fetch('/api/save', {method:'POST'})` | 请求头 `Origin: http://panel.example.com:8787`、`Host: panel.example.com:8787`、`Sec-Fetch-Site: same-origin` | — |
| 5. `guard` | `hostAllowed` 同上 | 通过 |
| 6. `requirePost` | POST ✓；`Sec-Fetch-Site: same-origin` ✓；`originAllowed("http://panel.example.com:8787", "panel.example.com:8787", "http", [...])` → 判据 1 命中 | **放行**（旧代码在这里 403） |
| 7. 落盘 | `writeAtomically(config.yml)`：写 `config.yml.tmp` → fsync → `ATOMIC_MOVE` 替换 | 成功 |
| 8. 生效 | `runTask` → `plugin.reload()` | 配置生效，返回"已保存并重载" |

同一场景的其它入口：局域网 IP 直连（`http://192.168.1.10:8787`，Host 与 Origin 一致 → 判据 1）、
反代终止 TLS（浏览器 `https://panel.example.com`，Host 头是 `panel.example.com`）：
不配 `trusted-proxies` 时 scheme 对不上（https ≠ http），但 `allowed-hosts` 里的
`panel.example.com`（不带端口）会命中判据 3 → 仍然放行；
若反代改了端口（`https://panel.example.com:8443` → `Host: panel.example.com:8787`），
要么把 `panel.example.com:8443` 写进 `allowed-hosts`（判据 2），要么配 `trusted-proxies: [127.0.0.1]`
让 `X-Forwarded-Proto: https` 生效（判据 1）。

必须继续被拒的：`Origin: https://evil.example.com`、`http://127.0.0.1:8787` 配 `Host: panel.example.com:8787`、
`http://panel.example.com:8787.evil.com`、`chrome-extension://...`、`Origin: null`。

### 落点

- `web/WebConfigServer.java:1377`（`requirePost`）、`:1417`（`originAllowed`）、`:1480`（`normalizeHost`）、
  `:1500`（`parseHostPort`）、`:1560`（`requestScheme`）、`:1574`（`trustedProxy`）
- `Settings.java:1408`（`webTrustedProxies()`，默认空列表）
- `src/main/resources/config.yml:625`（`allowed-hosts` 注释补充同源要求）、`:629`（新增 `trusted-proxies: []`）

### 验证方式

`WebOriginCheckTest`（9 个）：本机/局域网/域名 http 同源正例；`https` + 可信代理正例；
不配可信代理时 `https` 反例 + `allowed-hosts` 兜底正例；不带端口的 `allowed-hosts` 忽略端口、带端口必须对上；
跨站 5 类反例；`null`/缺省 Origin；畸形 Origin（带路径、无 scheme、无 Host）；默认端口省略写法；`parseHostPort` 严格性。

### 兼容性

旧配置不需要改：`allowed-hosts: []` + 本机 `127.0.0.1/localhost` 访问时，Origin 与 Host 天然同源，
判据 1 直接命中（行为与旧代码一致）。新增配置项 `web.trusted-proxies` 缺省为空列表，
老 `config.yml` 加载不报错（`getStringList` 拿不到就是空列表）。

---

## 5. N9 `/api/save` 与 `/api/file` 的落盘不原子

### 问题

`Files.writeString(file, body)`（默认 `CREATE` + `TRUNCATE`）直接覆盖目标：写盘过程中进程被杀、
磁盘满、宿主机断电 → `config.yml` 变成半份 YAML，而 YAML 通常仍能解析前半段，
于是被当成有效配置加载（接着 `plugin.reload()`），重启后地图、商店、外观集体回落默认值。
`/api/file` GET 与 `readFileQuietly` 还会把整份文件读进内存、无上限返回。

### 改法

- `writeAtomically(file, body)`（`WebConfigServer.java:599`）：写同目录 `<name>.tmp`
  （`CREATE` + `TRUNCATE_EXISTING`）→ `FileChannel.force(true)` → `Files.move(tmp, target, REPLACE_EXISTING, ATOMIC_MOVE)`；
  文件系统不支持原子改名时（`AtomicMoveNotSupportedException`）退化为 `REPLACE_EXISTING` 并留注释说明。
- 失败时**保留**临时文件、回 500、**不** reload。`/api/save` 与 `/api/file` POST 都走这条路径
  （`handleSave:710`、`handleFile:857`），两处的 500 文案里带上临时文件名，方便人工抢救。
- 读上限 `MAX_READ_FILE_BYTES = 2 MB`：`readCapped`（`:573`）供 `/api/config`、`/api/file` GET、
  `readFileQuietly`（掩码还原用）三处共用，超限回 413 并提示用 SSH 查看。

### 落点

`web/WebConfigServer.java:573`（`readCapped`）、`:599`（`writeAtomically`）、`:710`（`handleSave`）、`:857`（`handleFile`）。

### 验证方式

`WebAtomicWriteTest`（5 个）：替换成功且不残留 `.tmp`；新文件创建；**失败时目标原样、`.tmp` 保留且内容完整**
（把目标做成非空目录让 `move` 必定失败）；`readCapped` 超限返回 null / 文件不存在返回 null；
默认 2 MB 上限对正常配置不误伤。

### 兼容性

无配置变化。运维提示：如果日志里出现"临时文件 config.yml.tmp 已保留"，说明这次写入失败，
`config.yml` 仍是旧内容（没有被改坏），可以把 `.tmp` 手动改名为目标文件（内容完整）或直接删掉重试。

---

## 6. 测试与构建真实输出

命令（工作树内，离线）：

```
mvn -o test
mvn -o package
```

`mvn -o test` 尾部输出：

```
[INFO] Tests run: 123, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
[INFO] Total time:  2.762 s
```

`mvn -o package` 尾部输出：

```
[INFO] Tests run: 123, Failures: 0, Errors: 0, Skipped: 0
[INFO] Building jar: D:\A-Code\LiteBrawl\.worktrees\hardening\target\LiteBrawl-1.0.4-Release.jar
[INFO] Replacing original artifact with shaded artifact.
[INFO] BUILD SUCCESS
[INFO] Total time:  5.230 s
```

产物：`target/LiteBrawl-1.0.4-Release.jar` 18.05 MB（与 `-shaded.jar` 同尺寸，说明 shade 已替换）。

离线说明：本机 `~/.m2` 已含 `paper-api 1.21.1`、`sqlite-jdbc`、`mysql-connector-j`、`junit-jupiter`、
`maven-shade-plugin`，`-o` 模式没有触发任何下载，没有出现"缺依赖"的报错，所以如实给出的是上面这份结果。
**没有启动测试服**（其他任务可能占用端口/世界目录），所有运行时行为结论均为静态路径推演 + 单测覆盖。

新增/扩充的测试（共 38 个）：

| 测试类 | 数量 | 覆盖 |
|---|---|---|
| `data/ProfileLoadFailureTest` | 8 | N1：三态、失败不 hydrate、不覆盖已有数据、Found/Missing 决策 |
| `data/PendingItemsLimitTest` | 6 | N2：64 上限、整件截断、丢弃计数、回滚 |
| `data/SqlStorageMigrationTest`（+4） | 7 | N2：列类型 TEXT、方言差异、降级语句 |
| `shop/PendingDeliveryTest` | 4 | N13：落库先于交付、失败回滚、不重复 |
| `web/WebOriginCheckTest` | 9 | N6：同源正例/反例、可信代理、严格解析 |
| `web/WebAtomicWriteTest` | 5 | N9：原子替换、失败保留 tmp、读上限 |
| `web/WebProfileSaveGuardTest` | 2 | N1 旁路：未载入不写库 |

断言没有为了过测试而放宽：`findReturnsFailedOnBrokenTable` 显式断言"不能是 `Missing`"，
`serializationKeepsWholeItems` 断言每段仍是 6 段（不是只断言长度），
`failureRestoresQueue` 断言队列内容与顺序都一致。

---

## 7. 未完成 / 需要上级确认

1. **MySQL 实测缺失**（本机没有可连的 MySQL；离线也不允许装）。`MODIFY COLUMN` 的幂等性、
   `TEXT NULL` 的可空性、降级 INSERT 在严格模式下不再报 1364，全部按 MySQL 8 文档 + 方言差异推断，
   只做了 SQL 文本级断言（`mysqlDialectWidensWithModify`）。
   **风险**：`MODIFY COLUMN` 在 InnoDB 上可能导致**表重建**（大表会长时间锁写）。
   建议上线顺序：先在备份/从库上跑一次 `ALTER TABLE litebrawl_profiles MODIFY COLUMN pending_items TEXT NULL`
   观察 `SHOW WARNINGS` 与耗时，再在主库低峰执行。若表很大且不能停机，替代方案是
   **不改列类型**，只依赖"64 件上限 + 字节截断"（这两条已经能保证序列化结果永远 < 4096 字节），
   把 `MODIFY` 做成配置开关（默认关）——需要产品/运维确认走哪条。
2. **反代 TLS 场景仍需显式配置**：不配 `web.trusted-proxies` 也不把域名写进 `allowed-hosts` 时，
   `https` 页面的写操作仍会 403。这是有意的（不无条件信任 `X-Forwarded-Proto`），但意味着
   升级说明里必须写清"https 反向代理要配这两项之一"。目前只写在 `config.yml` 注释里，
   `COMPAT.md`/README 没有对应章节（本轮未改那些文件）。
3. **N13 的超时语义**：5 秒超时后异步写可能仍然晚到，把"已清空"写进库；此时内存里已回滚队列，
   不会重复发放，但库里状态会短暂与内存不一致，直到下一次完整保存把队列写回。若要求"绝对一致"，
   需要给 `Profile` 加批次号（`delivered_batch`）并让读取侧比对 —— 本轮没有做。
4. **网页玩家面板的读失败提示**：`profileOf` 读失败时返回 null，页面仍显示"没有数据"，
   只是日志里多了原因。要区分的话得给 `/api/me` 加 503 语义（改前端），本轮未做。
5. **N3/N4/N5/N7/N8/N10/N11/N12/N14 未修**：按用户给的顺序，这批排在功能之前、其余中低级问题之后。
   其中 N4（`hydrateFrom` 覆盖载入窗口内的修改）与本批 N1 相邻，建议下一批一起处理；
   N10 的 `web.trusted-proxies` 已经就位，但"按 XFF 限速"仍未做（`/api/link` 在反代后仍是全服共用一个桶）。
6. **SQLite 的列声明不改**：老 SQLite 库仍是 `VARCHAR(4096)`（SQLite 忽略长度，不影响写入）。
   要"看起来一样"就得重建表搬数据，风险大于收益 —— 如果想要统一，需要单独一个迁移任务。
7. **没有改动的地方**（明确列出以免误解）：`hotfix/`、`pom.xml` 依赖版本、`main`、`fix-audit`、
   其它三个工作树（`core-loop`、`custom-bin`、`feat-auto-...`）均未触碰；没有 push、没有建远端分支。
