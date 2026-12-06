package com.litebrawl.hotfix;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * 热更新代码补丁的模块接口。
 *
 * <p>沿用原版的签名（设计文档 §1 / §5）：补丁包里带一个 {@code .class}，
 * 实现这个接口，加载时由 {@link HotfixLoader} 用 {@code URLClassLoader} 装载并调用
 * {@link #enable}。</p>
 *
 * <p><b>能力边界（JVM 决定的）</b>：能热加载<b>新类名</b>的模块；
 * 不能替换已经加载过的类（同一次运行内同名类不会重新加载）。</p>
 */
public interface HotfixModule {

    /**
     * 启用模块。
     *
     * <p>抛异常会让整个补丁加载失败：加载器会回滚已经覆盖的配置并关掉 ClassLoader。</p>
     */
    void enable(LiteBrawlPlugin plugin, FileConfiguration manifest) throws Exception;

    /** 卸载时调用（默认什么都不做）。 */
    default void disable() {
    }
}
