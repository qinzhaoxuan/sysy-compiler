#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""错误恢复回归扫描：给正确的样例程序逐个删掉一个终结符，检查报错是否"恰好一条"。

原理：文法说明保证"每一行中最多只有一个错误"，所以
    - 删掉一个 ';'  → 该行应当只报 i
    - 删掉一个 ')'  → 该行应当只报 j
    - 删掉一个 ']'  → 该行应当只报 k
    - 删掉 && / || 的一半 → 该行应当只报 a
只要出现"报了多条""报在别的行""没报错"，就说明错误恢复（尤其 expect 失败后的
试探解析）被改坏了——加新文法时最容易踩这个坑。

用法：
    python tools/mutation_sweep.py                        # 扫 tools/samples/*.sy
    python tools/mutation_sweep.py 我的样例.sy [更多样例...]

要求：PATH 里有 java / javac（JDK 8 或更高）。
"""

import os
import shutil
import subprocess
import sys
import tempfile

try:                     # Windows 控制台默认 GBK，中文输出可能编不出去
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MAIN = "Compiler"            # 主类在第一层、默认包（sysy/ 下的类各自分包）
DELETABLE = {";": "i", ")": "j", "]": "k"}
PAIR_CHARS = "&|"


def build():
    """把工程编译到临时目录，返回 classes 目录。"""
    classes = tempfile.mkdtemp(prefix="sysy_classes_")
    r = subprocess.run(
        ["javac", "-encoding", "UTF-8", "-d", classes, "-sourcepath", ROOT,
         os.path.join(ROOT, "Compiler.java")],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if r.returncode != 0:
        print(r.stdout.decode("utf-8", "replace"))
        sys.exit("编译失败，先修好再扫描")
    return classes


def run(classes, text, work):
    if os.path.isdir(work):
        shutil.rmtree(work)
    os.makedirs(work)
    with open(os.path.join(work, "testfile.txt"), "w", encoding="utf-8") as f:
        f.write(text)
    subprocess.run(["java", "-cp", classes, MAIN], cwd=work,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    ep = os.path.join(work, "error.txt")
    if not os.path.exists(ep):
        return None                      # 没报错（写了 symbol.txt）
    with open(ep, encoding="utf-8") as f:
        return [ln.split() for ln in f.read().split("\n") if ln.strip()]


def mutate(lines, line_idx, col):
    new_line = lines[line_idx][:col] + lines[line_idx][col + 1:]
    return "\n".join(lines[:line_idx] + [new_line] + lines[line_idx + 1:])


def undetectable(lines, li, ci, ch):
    """判断这个变异是不是"任何编译器都判不出来"的，是就返回原因。

    两种情况（都只在删 ';' 时出现）：
      - 删掉的分号本来就是一条空语句（删完这一行只剩空白）→ 程序依然完全合法；
      - 下一行的行首就是分号 → 那个分号会被当作本条语句的分号消费掉，无从察觉。
    """
    if ch != ";":
        return None
    if lines[li][:ci].strip() == "" and lines[li][ci + 1:].strip() == "":
        return "整行空语句被删除，程序仍合法"
    for nxt in lines[li + 1:]:
        if nxt.strip() == "":
            continue
        return "被下一行的 ';' 顶替" if nxt.lstrip().startswith(";") else None
    return None


def sweep(classes, sample, work):
    text = open(sample, encoding="utf-8").read()
    lines = text.split("\n")

    cases = []
    for li, ln in enumerate(lines):
        for ci, ch in enumerate(ln):
            if ch in DELETABLE:
                cases.append((li, ci, ch, DELETABLE[ch]))
            elif ch in PAIR_CHARS and (ln[ci - 1:ci] == ch or ln[ci + 1:ci + 2] == ch):
                cases.append((li, ci, ch, "a"))

    bad, skipped = [], []
    for li, ci, ch, want_code in cases:
        errors = run(classes, mutate(lines, li, ci), work)
        want_line = str(li + 1)
        ok = (errors is not None and len(errors) == 1
              and errors[0] == [want_line, want_code])
        if ok:
            continue
        reason = undetectable(lines, li, ci, ch)
        if errors is None and reason:
            skipped.append((li + 1, ch, reason))
            continue
        got = "没报错" if errors is None else " | ".join(" ".join(e) for e in errors)
        bad.append((want_line, ci, ch, want_code, got))

    checked = len(cases) - len(skipped)
    print(f"\n{os.path.basename(sample)}：{len(cases)} 个变异，"
          f"检查 {checked}，通过 {checked - len(bad)}，不合格 {len(bad)}"
          + (f"（跳过 {len(skipped)} 个无法判定的）" if skipped else ""))
    for line, ch, reason in skipped:
        print(f"  跳过：行 {line:>3} 删 {ch!r} —— {reason}")
    for want_line, ci, ch, want_code, got in bad:
        print(f"  行 {want_line:>3} 第 {ci:>2} 列 删 {ch!r}  期望 '{want_line} {want_code}'，"
              f"实际：{got[:160]}")
    return len(bad)


def main():
    args = sys.argv[1:]
    if not args:
        sample_dir = os.path.join(ROOT, "tools", "samples")
        args = [os.path.join(sample_dir, n) for n in sorted(os.listdir(sample_dir))
                if n.endswith(".sy")]
    if not args:
        sys.exit("没有可扫描的样例")

    classes = build()
    work = tempfile.mkdtemp(prefix="sysy_mut_")
    total_bad = sum(sweep(classes, s, work) for s in args)
    print("\n扫描结束：" + ("全部通过" if total_bad == 0 else f"{total_bad} 处不合格"))
    sys.exit(0 if total_bad == 0 else 1)


if __name__ == "__main__":
    main()
