# LiteBrawl 完整背包与重生扩展

这是一个独立扩展 JAR，不修改 LiteBrawl 主插件源码。

## 功能

- 在完整 36 格玩家背包中移动或交换剑、弓、箭、食物；旧版 0-8 槽位配置自动兼容。
- 已选中的自动购买商品也会出现在同一个 36 格编辑器中，可提前指定发放位置。
- 主插件“个人设置”界面会增加“编辑完整背包”入口，也可直接使用 `/lbfullbag`。
- 可选立即重生：死亡结算后下一 tick 跳过死亡界面。
- 玩家可在“个人设置”或 `/lbrespawnbuy` 中自行启用、勾选重生后购买的商品。
- 玩家可选择“死后购买”或“每次开局总是购买”，自动购买商品也能在完整背包中摆位。
- 管理员可设置总开关、玩家默认开关和未自定义玩家的默认商品列表。
- 自动购买复用主插件商店购买流程，正常扣币、触发购买事件并进入待发队列。
- `/lbroom` 提供房间状态、回合战绩、倒计时开赛、全员治疗、发装、标题广播和房主传送。
- 自动替换新版个人设置界面的空白玻璃板，主插件功能按钮和扩展入口可以同时显示。

## 构建

要求 LiteBrawl `1.1.6`、Paper `1.21.1` 和 Java 21。

```bash
# 在 LiteBrawl 仓库根目录
mvn -B install -DskipTests

# 构建本扩展
mvn -B -f tools/extensions/full-inventory-respawn/pom.xml clean package
```

产物：

```text
tools/extensions/full-inventory-respawn/target/LiteBrawl-FullInventoryRespawn-1.3.0.jar
```

## 安装

把 JAR 放入：

```text
plugins/LiteBrawl/extensions/
```

Custom 版放入：

```text
plugins/LiteBrawl-Custom/extensions/
```

确保 `features.yml` 已开启扩展：

```yaml
features:
  extensions-enabled: true
  extensions-load-on-start: true
```

然后重启，或执行：

```text
/lb extension load LiteBrawl-FullInventoryRespawn-1.3.0.jar
```

## 命令

```text
/lbfullbag                 打开完整背包编辑器
/lbfullbag apply           将当前布局应用到现有开局装备
/lbfullbag reset           清除本扩展保存的位置，跟随主插件布局
/lbfullbag status          查看当前设置
/lbfullbag reload          重读扩展配置（需要 litebrawl.extension）

/lbrespawnbuy              打开个人重生购买方案（别名 /lbbuy）
/lbrespawnbuy test         立即按当前方案购买一次，验证扣币与待发队列
/lbrespawnbuy mode <after-death|always>  切换购买时机
/lbrespawnbuy reset        清除个人方案，恢复管理员默认设置
/lbrespawnbuy status       查看个人开关和已选商品
```

## 配置

扩展首次启用后生成 `extensions/full-inventory-respawn/config.yml`。

### 布局编辑

个人设置界面入口默认使用槽位 `35`，避开主插件私人房间的 `33`。配置文件可通过
`editor.button-slot` 修改；若配置槽位已被占用，扩展会自动寻找其他空槽位。
玩家选择新布局后，点击保存；
之后每次由 LiteBrawl 发放基础装备时，扩展会在下一 tick 按完整 36 格位置重新排列。

已被布局目标格占用的商店待发物品不会被删除：扩展会把它移入空出的槽位，背包已满时才掉落。
玩家选中的普通自动购买商品会作为额外物品显示在编辑器内；保存后，商品在下次开局
发放时会交换到对应槽位。未设置位置的自动购买商品仍按主插件默认方式发放。

### 立即重生

```yaml
immediate-respawn:
  enabled: true
```

主插件如果已经开启 `respawn.immediate.enabled`，扩展不会造成重复重生；扩展会在真正调用
重生前检查玩家是否仍处于死亡状态。

### 重生后自动购买

```yaml
auto-buy:
  enabled: true
  players-enabled-by-default: true
  # after-death = 死后购买；always = 每次开始进入战场前购买
  timing: after-death
  show-in-personal-gui: true
  button-slot: 36
  require-full-balance: false
  delay-ticks: 0
  items:
    - golden_apple
    - healing
```

`enabled` 是管理员总开关。玩家在个人界面保存过方案后，会使用自己的开关和商品列表；
没有保存过时使用 `players-enabled-by-default` 与管理员配置的 `items`。
`items` 使用 `shop.yml` 中 `shop.items` 下的 key。武器改名商品会被忽略。

玩家方案保存在主插件玩家档案的 `lbfullbag.buy.*` 设置中，会跨重启保留。
普通商品进入主插件的待发队列，**下一次点击开始进入战场时**发放，不会在重生后的
大厅背包里立刻出现；首句购买完成提示会同时显示当前待发队列数量。
箭袋扩容会在重生后直接生效。使用 `/lbrespawnbuy test` 可以立即验证一次购买。

## 购买时机

- `after-death` / 死后购买：玩家死亡重生时结算一次；快速点击开始也会在入场前兜底结算。
- `always` / 总是购买：每次点击开始物品或执行 `/start` 前结算，正常存活打完一局后再次
  开始也会重新购买。

玩家可在 `/lbbuy` 界面点击“购买时机”按钮切换，也可执行
`/lbrespawnbuy mode after-death|always`。管理员配置中的 `auto-buy.timing` 是未设置
个人时机时的默认值。

## 私人房间扩展工具

扩展注册 `/lbroom`（别名 `/lbr`），提供主插件基础管理界面之外的会话级工具：

- `/lbroom status`：查看房间、房主、成员、准备、观战、回合和邀请码状态。
- `/lbroom stats [reset]`：查看本房间会话击杀、死亡、胜场排行；房主可清零。
- `/lbroom code`：单独查看当前邀请码。
- `/lbroom ready`：切换准备状态。
- `/lbroom start`：房主或管理员开始回合。
- `/lbroom countdown [秒]`：房间内倒计时，到点后自动尝试开始回合。
- `/lbroom heal`：房主恢复全员生命、饱食度、火焰并移除主要负面效果。
- `/lbroom kit`：房主为停留在房间大厅的成员重新发放基础装备。
- `/lbroom title <主标题|副标题>`：向整个房间显示标题。
- `/lbroom tp <成员> [here]`：房主或管理员传送到成员身边，或把成员传送到自己身边；
  战斗状态下会阻止普通房主传送。

新版本主插件个人设置会预先铺满空白玻璃板，扩展现在会识别并替换这些空白玻璃板，
不会覆盖私人房间、排行榜、外观等真实功能按钮。

## MySQL 适配

扩展不单独维护玩家数据库；布局、购买方案、购买时机和待落位队列全部写入主插件
`Profile.settings`，因此 SQLite 与 MySQL 共用同一套玩家档案。

主插件启动时会自动把旧 MySQL 的 `settings VARCHAR(512)` 迁移为 `TEXT`，避免商品列表、
背包位置和购买队列累计后触发 `Data truncation`。无需手工执行 ALTER TABLE。

## 槽位迁移

扩展 `1.1.0` 及更早版本的默认入口为完整背包 `33`、重生购买 `35`。升级到 `1.1.1`
后会自动把配置迁移为 `35` 和 `36`，避免与私人房间入口 `33` 冲突；当前配置版本为 `5`。
旧版默认的空 `auto-buy.items` 也会在升级时补入 `golden_apple` 和 `healing`，
避免总开关已开启却没有任何商品可买。
旧版 `delay-ticks` 为 `0-2` 时会迁移为 `0`，在重生事件中立即完成购买；同时每次死亡
只结算一次，入场事件还会检查尚未结算的购买，保证商品进入本次开局的待发发放。
