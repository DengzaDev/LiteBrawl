package com.litebrawl.filter;

import com.litebrawl.LiteBrawlPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 聊天违禁词过滤（AC 自动机）。
 *
 * <p>词表一行一个词，{@code #} 开头是注释、空行忽略。加载后构建一次自动机，
 * 匹配是线性的 O(文本长度)，与词库大小无关——所以几万条词也几乎零开销。</p>
 *
 * <p><b>规模建议</b>：1 万词约 5 MB 内存、10 万词约 50 MB，都在可接受范围；
 * 再往上（百万级）构建时间和内存会开始明显，不建议。</p>
 */
public final class ChatFilterService {

    private final LiteBrawlPlugin plugin;
    private final List<Node> trie = new ArrayList<>();
    private int wordCount;

    public ChatFilterService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    /** 自动机节点。 */
    private static final class Node {
        final Map<Character, Integer> next = new HashMap<>(4);
        int fail;
        /** 以本节点结尾的词长度；0 表示不是任何词的结尾。 */
        int depth;
    }

    public int wordCount() {
        return wordCount;
    }

    public boolean isEmpty() {
        return wordCount == 0;
    }

    /** 读取词表并重建自动机。文件不存在时清空词库并返回 0。 */
    public synchronized int load(File file) {
        trie.clear();
        wordCount = 0;
        trie.add(new Node());   // 根节点
        if (file == null || !file.isFile()) {
            return 0;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            plugin.getLogger().warning("读取违禁词表失败: " + ex.getMessage());
            return 0;
        }
        for (String raw : lines) {
            if (raw == null) {
                continue;
            }
            String word = raw.trim();
            if (word.isEmpty() || word.startsWith("#")) {
                continue;
            }
            insert(word.toLowerCase(Locale.ROOT));
            wordCount++;
        }
        buildFailures();
        return wordCount;
    }

    private void insert(String word) {
        int cur = 0;
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            Integer next = trie.get(cur).next.get(c);
            if (next == null) {
                trie.add(new Node());
                next = trie.size() - 1;
                trie.get(cur).next.put(c, next);
            }
            cur = next;
        }
        trie.get(cur).depth = word.length();
    }

    /** BFS 构建失败指针，并把「后缀也是词」的情况一并标记，避免漏判。 */
    private void buildFailures() {
        Deque<Integer> queue = new ArrayDeque<>();
        for (int child : trie.get(0).next.values()) {
            trie.get(child).fail = 0;
            queue.add(child);
        }
        while (!queue.isEmpty()) {
            int u = queue.poll();
            for (Map.Entry<Character, Integer> entry : trie.get(u).next.entrySet()) {
                char c = entry.getKey();
                int v = entry.getValue();
                int f = trie.get(u).fail;
                while (f != 0 && !trie.get(f).next.containsKey(c)) {
                    f = trie.get(f).fail;
                }
                Integer jump = trie.get(f).next.get(c);
                int failTo = (jump != null && jump != v) ? jump : 0;
                trie.get(v).fail = failTo;
                if (trie.get(v).depth == 0) {
                    trie.get(v).depth = trie.get(failTo).depth;
                }
                queue.add(v);
            }
        }
    }

    /** 文本里是否含有违禁词（不做替换，用于提示判断）。 */
    public synchronized boolean contains(String text) {
        return !mask(text).isEmpty();
    }

    /**
     * 过滤文本：把所有命中的片段替换成 {@code replacement}（连续命中合并成一个）。
     *
     * @return 过滤后的文本；没有命中时原样返回同一个对象
     */
    public synchronized String filter(String text, String replacement) {
        List<int[]> hits = mask(text);
        if (hits.isEmpty()) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length() + 8);
        int last = 0;
        for (int[] range : hits) {
            out.append(text, last, range[0]).append(replacement);
            last = range[1];
        }
        out.append(text, last, text.length());
        return out.toString();
    }

    /** 返回命中的区间 [start, end)，已合并重叠部分。 */
    private List<int[]> mask(String text) {
        List<int[]> hits = new ArrayList<>();
        if (wordCount == 0 || text == null || text.isEmpty()) {
            return hits;
        }
        boolean[] marked = new boolean[text.length()];
        int cur = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = Character.toLowerCase(text.charAt(i));
            while (cur != 0 && !trie.get(cur).next.containsKey(c)) {
                cur = trie.get(cur).fail;
            }
            Integer next = trie.get(cur).next.get(c);
            cur = next == null ? 0 : next;
            int depth = trie.get(cur).depth;
            if (depth > 0) {
                int start = i - depth + 1;
                for (int k = Math.max(0, start); k <= i; k++) {
                    marked[k] = true;
                }
            }
        }
        // 把连续的标记合并成区间，替换时只插一次 ***
        int i = 0;
        while (i < marked.length) {
            if (!marked[i]) {
                i++;
                continue;
            }
            int start = i;
            while (i < marked.length && marked[i]) {
                i++;
            }
            hits.add(new int[]{start, i});
        }
        return hits;
    }
}
