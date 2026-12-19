# LiteBrawl 扩展示例

扩展 JAR 放入 `plugins/LiteBrawl/extensions/`，启动时自动加载；Custom 版目录为
`plugins/LiteBrawl-Custom/extensions/`。加载后使用 `/lb extension list` 查看。

```powershell
javac -encoding UTF-8 -cp "LiteBrawl-1.1.5-Release.jar" -d build `
  src/com/example/litebrawl/ExampleExtension.java
jar --create --file LiteBrawl-Example-1.0.0.jar `
  -C build . -C . litebrawl-extension.yml
```

跨服务端版本升级扩展时，用目标服务端对应的 Paper API 重新编译。扩展代码拥有与服务端
插件相同的 JVM 权限，只安装可信来源的 JAR。
