#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把分包的源码，打包成平台要求的一层目录（默认包）的提交目录。

工程里主类 Compiler.java 在最外层且在默认包，其余类按 sysy.* 分包放在 sysy/ 下。
平台收到的是一个"所有 .java 平铺在同一层、没有 package 声明"的目录（见原 Compiler.zip），
所以这里做三件事：
  1. 把第一层的 Compiler.java 与 sysy/ 下所有 .java 复制到 submit/ 同一层，
     并去掉 package 声明与工程内部的 import；
  2. 复制 config.json（平台用它判断语言与目标代码）和一份样例 testfile.txt；
  3. 用 javac 编译 submit/ 里的源码并在样例上跑一遍，确认产物可用。

用法：
    python tools/make_submission.py            # 生成 submit/ 并验证
    python tools/make_submission.py --zip      # 额外生成 Compiler_submit.zip
"""

import os
import shutil
import subprocess
import sys
import tempfile

try:                     # Windows 控制台默认 GBK，javac 输出的中文可能编不出去
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "sysy")           # 分包源码目录（主类不在里面）
MAIN = os.path.join(ROOT, "Compiler.java")  # 第一层的主类
OUT = os.path.join(ROOT, "submit")
ZIP_PATH = os.path.join(ROOT, "Compiler_submit.zip")


def collect_sources():
    files = []
    if os.path.exists(MAIN):
        files.append(MAIN)
    for base, _dirs, names in os.walk(SRC):
        for n in names:
            if n.endswith(".java"):
                files.append(os.path.join(base, n))
    return sorted(files)


def strip_package(text):
    """删掉 package 声明与工程内部的 import（拍平后都在默认包，不需要 import）。

    只删 {@code package} 与 {@code import sysy.*} / {@code import static sysy.*}，
    JDK 自带包的 import（java.util 等）保留。
    """
    lines = text.split("\n")
    out, i = [], 0
    while i < len(lines):
        line = lines[i]
        if line.startswith("package "):
            i += 1
            if i < len(lines) and lines[i].strip() == "":
                i += 1                       # 顺手吃掉紧跟的空行
            continue
        if line.startswith("import sysy.") or line.startswith("import static sysy."):
            i += 1
            continue
        out.append(line)
        i += 1
    return "\n".join(out)


def main():
    if os.path.isdir(OUT):
        shutil.rmtree(OUT)
    os.makedirs(OUT)

    sources = collect_sources()
    if not sources:
        sys.exit(f"没找到源码：{SRC}")

    for path in sources:
        name = os.path.basename(path)
        with open(path, encoding="utf-8") as f:
            text = f.read()
        with open(os.path.join(OUT, name), "w", encoding="utf-8", newline="\n") as f:
            f.write(strip_package(text))
        print(f"  {os.path.relpath(path, ROOT):45s} -> submit/{name}")

    for extra in ("config.json", "testfile.txt"):
        p = os.path.join(ROOT, extra)
        if os.path.exists(p):
            shutil.copy(p, os.path.join(OUT, extra))

    # ---- 编译验证 ----
    classes = tempfile.mkdtemp(prefix="sysy_submit_")
    javac = subprocess.run(
        ["javac", "-encoding", "UTF-8", "-d", classes] +
        [os.path.join(OUT, n) for n in os.listdir(OUT) if n.endswith(".java")],
        cwd=OUT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if javac.returncode != 0:
        print(javac.stdout.decode("utf-8", "replace"))
        sys.exit("提交目录编译失败！请检查上面的 javac 输出")

    # ---- 用样例跑一遍 ----
    work = tempfile.mkdtemp(prefix="sysy_run_")
    shutil.copy(os.path.join(OUT, "testfile.txt"), os.path.join(work, "testfile.txt"))
    run = subprocess.run(["java", "-cp", classes, "Compiler"], cwd=work,
                         stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    produced = [n for n in ("error.txt", "symbol.txt")
                if os.path.exists(os.path.join(work, n))]
    if run.returncode != 0 or not produced:
        print(run.stdout.decode("utf-8", "replace"))
        sys.exit("提交目录能编译，但运行样例没有产出 error.txt / symbol.txt")
    print(f"编译通过；样例产出：{', '.join(produced)}")

    if "--zip" in sys.argv:
        import zipfile
        with zipfile.ZipFile(ZIP_PATH, "w", zipfile.ZIP_DEFLATED) as z:
            for n in sorted(os.listdir(OUT)):
                z.write(os.path.join(OUT, n), n)
        print(f"已打包：{ZIP_PATH}")

    print(f"\n提交目录就绪：{OUT}（把这个目录里的文件上传/打包即可）")


if __name__ == "__main__":
    main()
