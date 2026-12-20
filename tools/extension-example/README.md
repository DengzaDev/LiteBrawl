# LiteBrawl 扩展示例

扩展 JAR 放入 `plugins/LiteBrawl/extensions/`，启动时自动加载；Custom 版目录为
`plugins/LiteBrawl-Custom/extensions/`。加载后使用 `/lb extension list` 查看。

推荐使用 Maven，把 LiteBrawl JAR 安装到本地仓库，并同时声明 `paper-api`
（`provided`）依赖后执行 `mvn clean package`。完整 `pom.xml`、命令、事件和
生命周期说明见仓库中的 `docs/EXTENSION_DEVELOPMENT.md`。

跨服务端版本升级扩展时，用目标服务端对应的 Paper API 重新编译。扩展代码拥有与服务端
插件相同的 JVM 权限，只安装可信来源的 JAR。
