#!/usr/bin/env python3
"""审计 LiteBrawl 的 i18n 覆盖情况。

- 统计 lang/zh_CN.yml 与 lang/en_US.yml 的叶子键
- 找出「代码里引用了但语言文件里没有」的键
- 找出「语言文件里有但代码里从没引用」的键（死键）
- 找出代码里仍然硬编码的玩家可见文案

一次性工具，不参与构建。
"""
import os
import re
import sys
import yaml

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LANG_DIR = os.path.join(ROOT, "src", "main", "resources", "lang")
SRC_DIR = os.path.join(ROOT, "src", "main", "java")


def leaf_keys(path):
    with open(path, "r", encoding="utf-8") as fh:
        data = yaml.safe_load(fh) or {}
    out = set()

    def walk(node, prefix):
        if isinstance(node, dict):
            for k, v in node.items():
                walk(v, prefix + [str(k)])
        elif isinstance(node, list):
            out.add(".".join(prefix))
        else:
            out.add(".".join(prefix))

    walk(data, [])
    return out


def java_sources():
    for dirpath, _, files in os.walk(SRC_DIR):
        for f in files:
            if f.endswith(".java"):
                yield os.path.join(dirpath, f)


def main():
    zh = leaf_keys(os.path.join(LANG_DIR, "zh_CN.yml"))
    en = leaf_keys(os.path.join(LANG_DIR, "en_US.yml"))

    print("== 语言文件键数 ==")
    print("zh_CN: %d  en_US: %d" % (len(zh), len(en)))
    only_zh = sorted(zh - en)
    only_en = sorted(en - zh)
    if only_zh:
        print("只在 zh_CN 有的键 (%d):" % len(only_zh))
        for k in only_zh:
            print("   ", k)
    if only_en:
        print("只在 en_US 有的键 (%d):" % len(only_en))
        for k in only_en:
            print("   ", k)

    # ---- 代码里引用的字面量键 ----
    literal = re.compile(r'"((?:[a-z][a-z0-9]*(?:\.[a-z0-9][a-z0-9-]*)+))"')
    referenced = set()
    for path in java_sources():
        with open(path, "r", encoding="utf-8") as fh:
            for line in fh:
                if line.lstrip().startswith("//") or line.lstrip().startswith("*"):
                    continue
                for m in literal.finditer(line):
                    referenced.add(m.group(1))

    missing = sorted(k for k in referenced if k not in zh and k not in en)
    print("\n== 代码里出现、语言文件里没有的「像键名」的字符串 (%d) ==" % len(missing))
    for k in missing:
        print("   ", k)

    dead = sorted(k for k in (zh | en) if k not in referenced and not k.startswith("meta."))
    print("\n== 语言文件里有、代码里没直接引用（可能死键）(%d) ==" % len(dead))
    for k in dead:
        print("   ", k)


if __name__ == "__main__":
    main()
