package com.litebrawl.filter;

import com.litebrawl.LiteBrawlPlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 违禁词 AC 自动机。 */
class ChatFilterTest {

    @TempDir
    Path tempDir;

    private ChatFilterService filter;

    @BeforeEach
    void setUp() {
        // plugin 只用于打日志，这里传 null 不影响纯匹配逻辑（load 出错时才用到）
        filter = new ChatFilterService((LiteBrawlPlugin) null);
    }

    private void loadWords(String... words) throws IOException {
        Path file = tempDir.resolve("words.txt");
        StringBuilder sb = new StringBuilder("# 注释行\n\n");
        for (String w : words) {
            sb.append(w).append('\n');
        }
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
        int n = filter.load(file.toFile());
        assertEquals(words.length, n, "加载的词条数应与输入一致（注释和空行不计）");
    }

    @Test
    @DisplayName("基本命中")
    void basicHit() throws IOException {
        loadWords("外挂", "加群");
        assertTrue(filter.contains("有人卖外挂啊"));
        assertFalse(filter.contains("今天天气不错"));
    }

    @Test
    @DisplayName("英文不区分大小写")
    void caseInsensitive() throws IOException {
        loadWords("Cheat");
        assertTrue(filter.contains("he is a CHEAT"));
        assertTrue(filter.contains("cheat"));
    }

    @Test
    @DisplayName("重叠命中会被合并成一个替换符")
    void overlappingMerged() throws IOException {
        loadWords("外挂", "挂逼");
        // "外挂逼" 里 外挂 与 挂逼 重叠，应合并成一段
        assertEquals("卖 *** 的", filter.filter("卖 外挂逼 的", "***"));
    }

    @Test
    @DisplayName("多个不连续命中分别替换")
    void multipleHits() throws IOException {
        loadWords("加群", "外挂");
        assertEquals("*** 和 *** 都不行", filter.filter("加群 和 外挂 都不行", "***"));
    }

    @Test
    @DisplayName("没有命中时原样返回（同一个对象）")
    void noHitReturnsSame() throws IOException {
        loadWords("外挂");
        String text = "正常聊天内容";
        assertTrue(text == filter.filter(text, "***"), "未命中应返回原字符串，避免无谓分配");
    }

    @Test
    @DisplayName("一个词是另一个词的后缀时也要命中")
    void suffixWordMatched() throws IOException {
        loadWords("挂", "外挂");
        assertTrue(filter.contains("外挂"));
        assertTrue(filter.contains("这挂"));
    }

    @Test
    @DisplayName("空词表时不过滤")
    void emptyWordList() throws IOException {
        loadWords();
        assertTrue(filter.isEmpty());
        assertEquals("随便说点啥", filter.filter("随便说点啥", "***"));
        assertFalse(filter.contains("随便说点啥"));
    }

    @Test
    @DisplayName("文件不存在时安全降级为空词表")
    void missingFile() {
        int n = filter.load(tempDir.resolve("not-exist.txt").toFile());
        assertEquals(0, n);
        assertTrue(filter.isEmpty());
    }

    @Test
    @DisplayName("三种替换符都正常工作")
    void customReplacement() throws IOException {
        loadWords("外挂");
        assertEquals("a*b", filter.filter("a外挂b", "*"));
        assertEquals("a[b]b".replace("[b]", "[屏蔽]"), filter.filter("a外挂b", "[屏蔽]"));
    }
}
