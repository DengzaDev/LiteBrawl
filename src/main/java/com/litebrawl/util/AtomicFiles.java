package com.litebrawl.util;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * 原子落盘：写同目录的 {@code <名字>.tmp}，fsync 之后再 {@code ATOMIC_MOVE} 替换目标。
 *
 * <p>直接 {@code Files.writeString(target)}（默认 CREATE + TRUNCATE）写到一半断电/磁盘满，
 * 目标文件就是半份内容 —— 配置还能被解析，于是被当成有效配置加载，
 * 重启后各项集体回落默认值（N9）。</p>
 *
 * <p>失败时**保留**临时文件（里面是这次要写的完整内容，可人工抢救），
 * 由调用方报告失败并且**不** reload。</p>
 */
public final class AtomicFiles {

    private AtomicFiles() {
    }

    /**
     * 原子写文件。
     *
     * @throws IOException 写临时文件或替换失败；目标文件保持原样
     */
    public static void writeAtomically(File file, String body) throws IOException {
        Path target = file.toPath();
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        Files.writeString(tmp, body, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        // 先把内容刷到盘上再改名，否则断电后可能出现"名字换了、内容还是空的"
        try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
        try {
            Files.move(tmp, target,
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            // 少数文件系统（部分网络盘/容器卷）不支持原子改名，只能退化成"先删后改名"
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** 临时文件路径（日志里要告诉管理员半成品在哪）。 */
    public static File tempSibling(File file) {
        return new File(file.getParentFile(), file.getName() + ".tmp");
    }
}
