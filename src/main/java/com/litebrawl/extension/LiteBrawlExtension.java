package com.litebrawl.extension;

/**
 * LiteBrawl 扩展入口。
 *
 * <p>扩展 JAR 必须包含 {@code litebrawl-extension.yml}，并声明实现了本接口的
 * {@code main} 类。扩展代码直接运行在服务端 JVM 中，权限等同普通 Bukkit 插件，
 * 只应安装可信来源的 JAR。</p>
 */
public interface LiteBrawlExtension {

    /** 扩展启用。抛出异常时加载器会回滚并卸下该扩展。 */
    void onEnable(ExtensionContext context) throws Exception;

    /** 扩展停用；默认无需处理。 */
    default void onDisable() {
    }
}
