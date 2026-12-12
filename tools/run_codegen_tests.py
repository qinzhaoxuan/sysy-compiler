#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""代码生成回归测试。

对 tools/codegen_tests/ 下的每个 .sy：
  1. 编译工程（javac），在临时目录里跑 Compiler，要求不产生 error.txt；
  2. 若安装了 llvmlite，解析并验证 llvm_ir.txt（LLVM IR 语法/类型）；
  3. 用 MARS 运行 mips.txt，与 cases.json 中的期望输出逐字节比较；
  4. 可选 --opt-diff：再用 --opt 编译一次，要求程序输出与 O0 完全一致。

用法：
    python tools/run_codegen_tests.py
    python tools/run_codegen_tests.py --opt-diff
    python tools/run_codegen_tests.py t1.sy t5.sy      # 只跑指定用例

依赖：JDK 8+，以及 tools/mars/Mars4_5.jar（MARS 模拟器）。
"""

import json
import os
import shutil
import subprocess
import sys
import tempfile

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TESTS = os.path.join(ROOT, "tools", "codegen_tests")
MARS = os.path.join(ROOT, "tools", "mars", "Mars4_5.jar")


def build_compiler():
    classes = tempfile.mkdtemp(prefix="sysy_test_classes_")
    r = subprocess.run(
        ["javac", "-encoding", "UTF-8", "-d", classes, "-sourcepath", ROOT,
         os.path.join(ROOT, "Compiler.java")],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if r.returncode != 0:
        print(r.stdout.decode("utf-8", "replace"))
        sys.exit("编译失败，先修好再跑测试")
    return classes


def compile_one(classes, sy_path, extra_args, work):
    if os.path.isdir(work):
        shutil.rmtree(work)
    os.makedirs(work)
    shutil.copy(sy_path, os.path.join(work, "testfile.txt"))
    r = subprocess.run(["java", "-cp", classes, "Compiler"] + extra_args,
                       cwd=work, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if r.returncode != 0:
        return "编译器崩溃：\n" + r.stderr.decode("utf-8", "replace")
    ep = os.path.join(work, "error.txt")
    if os.path.exists(ep):
        return "源程序被判为错误：\n" + open(ep, encoding="utf-8").read().strip()
    if not os.path.exists(os.path.join(work, "mips.txt")):
        return "没有生成 mips.txt"
    if not os.path.exists(os.path.join(work, "llvm_ir.txt")):
        return "没有生成 llvm_ir.txt"
    return None


def verify_llvm(work):
    try:
        import llvmlite.binding as llvm
    except Exception:
        return None                              # 没装 llvmlite 就跳过
    try:
        src = open(os.path.join(work, "llvm_ir.txt"), encoding="utf-8").read()
        mod = llvm.parse_assembly(src)
        mod.verify()
        return None
    except Exception as e:
        return "LLVM IR 校验失败：" + str(e)[:500]


def run_mars(work, stdin_text):
    if not os.path.exists(MARS):
        return None, "找不到 MARS：" + MARS
    try:
        r = subprocess.run(["java", "-jar", MARS, "nc", "mips.txt"], cwd=work,
                           input=stdin_text.encode("utf-8"), stdout=subprocess.PIPE,
                           stderr=subprocess.PIPE, timeout=90)
    except subprocess.TimeoutExpired:
        return None, "MARS 运行超时（可能死循环）"
    out = r.stdout.decode("utf-8", "replace")
    combined = out + r.stderr.decode("utf-8", "replace")
    if "Warning in" in combined or "Error in" in combined:
        return None, "MARS 汇编/运行报错：\n" + combined[:800]
    return out, None


def normalize(s):
    return s.replace("\r\n", "\n").rstrip("\n")


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    opt_diff = "--opt-diff" in sys.argv
    manifest_path = os.path.join(TESTS, "cases.json")
    cases = json.load(open(manifest_path, encoding="utf-8"))
    names = args if args else sorted(cases)

    classes = build_compiler()
    base = tempfile.mkdtemp(prefix="sysy_codegen_")
    fail = 0
    for name in names:
        if name not in cases:
            print(name, "不在 cases.json 中")
            fail += 1
            continue
        sy = os.path.join(TESTS, name)
        if not os.path.exists(sy):
            print(name, "缺少源文件")
            fail += 1
            continue
        case = cases[name]
        work = os.path.join(base, name + ".o0")
        err = compile_one(classes, sy, [], work)
        if err is None:
            err = verify_llvm(work)
        if err is None:
            out, err = run_mars(work, case.get("input", ""))
            if err is None and normalize(out) != normalize(case.get("expected", "")):
                err = "输出不一致：got=%r want=%r" % (
                    normalize(out), normalize(case.get("expected", "")))
        if err is None and opt_diff:
            work_opt = os.path.join(base, name + ".o1")
            err = compile_one(classes, sy, ["--opt"], work_opt)
            if err is None:
                err = verify_llvm(work_opt)
            if err is None:
                out1, err = run_mars(work_opt, case.get("input", ""))
                if err is None:
                    out0, err = run_mars(work, case.get("input", ""))
                    if err is None and normalize(out0) != normalize(out1):
                        err = "O0/O1 输出不一致：O0=%r O1=%r" % (
                            normalize(out0), normalize(out1))
        if err:
            print(name, "FAIL")
            print("  " + err.replace("\n", "\n  "))
            fail += 1
        else:
            print(name, "ok" + ("（含 O0/O1 对比）" if opt_diff else ""))
    print("\n用例数：%d，失败：%d" % (len(names), fail))
    sys.exit(1 if fail else 0)


if __name__ == "__main__":
    main()
