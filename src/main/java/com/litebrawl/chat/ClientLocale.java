package com.litebrawl.chat;

import java.util.Locale;

/**
 * 客户端语言（Minecraft 的 locale 标签，如 {@code zh_cn} / {@code en_us}）到语言文件代码的匹配。
 *
 * <p>纯函数，不碰 Bukkit，便于单元测试。匹配顺序：完整标签 → 语言部分（{@code zh}）。
 * 匹配不到返回 null，由调用方落到服务器默认语言——客户端给了 {@code ja_jp}
 * 而服务器只有中英两套时，玩家看到的是默认语言而不是空白。</p>
 */
public final class ClientLocale {

    private ClientLocale() {
    }

    /**
     * 把客户端标签规范化。
     *
     * @param clientTag Minecraft 的 locale 字符串（{@code zh_cn}、{@code en_US}、{@code zh-CN} 都接受）
     * @return 规范化后的标签（{@code zh_CN}）；空输入返回空串
     */
    public static String tag(String clientTag) {
        return LangFile.normalizeCode(clientTag);
    }

    /**
     * 客户端标签 → 语言文件代码。
     *
     * @return 命中的语言代码；没命中返回 null（调用方应回落到服务器默认语言）
     */
    public static String match(LangCatalog catalog, String clientTag) {
        if (catalog == null) {
            return null;
        }
        String tag = tag(clientTag);
        if (tag.isEmpty()) {
            return null;
        }
        String exact = catalog.resolveToken(tag);
        if (exact != null) {
            return exact;
        }
        // en_GB 之类：服务器没有英式英语，但有 en_US 时就该给英语而不是中文
        String language = tag.split("_", 2)[0];
        if (!language.isEmpty() && !language.equals(tag.toLowerCase(Locale.ROOT))) {
            return catalog.resolveToken(language);
        }
        return null;
    }
}
