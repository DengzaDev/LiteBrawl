#!/usr/bin/env python3
"""把残留的中文硬编码按「谁会看到它」分类，输出成清单。

一次性工具，不参与构建。用来写交付报告里的「残留硬编码清单」。
"""
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "src", "main", "java")

CN = re.compile(r"[\u4e00-\u9fff]")
LOGGER = re.compile(r"getLogger\(\)|\.warning\(|\.info\(|\.severe\(|log\.info|log\.warning")

# 判定「这段中文给谁看」的规则
RULES = [
    ("网页面板", re.compile(r"WebConfigServer")),
    ("控制台/日志", re.compile(r"HotfixLoader|EmeraldScanner|SqlStorage|BackupService|LiteBrawlPlugin|BotService|MapService|Json")),
    ("服务端自有内容", re.compile(r"Settings\.java|BoardType\.java|Period\.java|CosmeticType\.java|NpcService\.java|BoostService\.java")),
    ("管理员命令", re.compile(r"RootCommand\.java")),
    ("玩家可见", re.compile(r".")),
]


def classify(path, line):
    if LOGGER.search(line):
        return "控制台/日志"
    for name, pattern in RULES:
        if pattern.search(path):
            return name
    return "玩家可见"


def main():
    buckets = {}
    for dirpath, _, files in os.walk(SRC):
        for name in files:
            if not name.endswith(".java"):
                continue
            full = os.path.join(dirpath, name)
            rel = os.path.relpath(full, SRC)
            with open(full, "r", encoding="utf-8") as fh:
                for no, line in enumerate(fh, 1):
                    stripped = line.strip()
                    if not CN.search(line):
                        continue
                    if stripped.startswith("//") or stripped.startswith("*") or stripped.startswith("/*"):
                        continue
                    kind = classify(rel, line)
                    buckets.setdefault(kind, []).append((rel, no, stripped))

    total = sum(len(v) for v in buckets.values())
    print("残留中文硬编码共 %d 处\n" % total)
    for kind in ["玩家可见", "管理员命令", "服务端自有内容", "控制台/日志", "网页面板"]:
        items = buckets.get(kind, [])
        print("== %s：%d 处 ==" % (kind, len(items)))
        files = {}
        for rel, no, text in items:
            files.setdefault(rel, []).append((no, text))
        for rel in sorted(files):
            print("  %s (%d)" % (rel, len(files[rel])))
        print()


if __name__ == "__main__":
    main()
