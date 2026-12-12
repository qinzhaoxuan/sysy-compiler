#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""LLVM IR 语义回归测试（可选，需要 llvmlite）。

tools/jit_tests/ 下的程序不包含 I/O，main 直接返回计算结果。
本脚本把编译器生成的 llvm_ir.txt 交给 llvmlite JIT 执行，检查 main 的返回值。
这样可以独立于 MIPS 后端验证 LLVM IR 的语义（数组、循环、switch、char、static 等）。

用法：python tools/run_llvm_jit_tests.py
"""

import ctypes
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
TESTS = os.path.join(ROOT, "tools", "jit_tests")


def build_compiler():
    classes = tempfile.mkdtemp(prefix="sysy_jit_classes_")
    r = subprocess.run(
        ["javac", "-encoding", "UTF-8", "-d", classes, "-sourcepath", ROOT,
         os.path.join(ROOT, "Compiler.java")],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if r.returncode != 0:
        print(r.stdout.decode("utf-8", "replace"))
        sys.exit("编译失败")
    return classes


def main():
    try:
        import llvmlite.binding as llvm
    except Exception:
        print("未安装 llvmlite，跳过 LLVM JIT 测试（pip install llvmlite）")
        return
    llvm.initialize_native_target()
    llvm.initialize_native_asmprinter()

    cases = json.load(open(os.path.join(TESTS, "cases.json"), encoding="utf-8"))
    classes = build_compiler()
    base = tempfile.mkdtemp(prefix="sysy_jit_")
    fail = 0
    for name in sorted(cases):
        work = os.path.join(base, name)
        os.makedirs(work)
        shutil.copy(os.path.join(TESTS, name), os.path.join(work, "testfile.txt"))
        r = subprocess.run(["java", "-cp", classes, "Compiler"], cwd=work,
                           stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        ep = os.path.join(work, "error.txt")
        if r.returncode != 0 or os.path.exists(ep):
            print(name, "FAIL：编译失败")
            fail += 1
            continue
        try:
            mod = llvm.parse_assembly(open(os.path.join(work, "llvm_ir.txt"),
                                           encoding="utf-8").read())
            mod.verify()
            tm = llvm.Target.from_default_triple().create_target_machine()
            eng = llvm.create_mcjit_compiler(mod, tm)
            eng.finalize_object()
            fn = ctypes.CFUNCTYPE(ctypes.c_int32)(eng.get_function_address("main"))
            got = fn()
        except Exception as e:
            print(name, "FAIL：JIT 失败", type(e).__name__, str(e)[:300])
            fail += 1
            continue
        want = cases[name]
        if got != want:
            print(name, "FAIL：got=%r want=%r" % (got, want))
            fail += 1
        else:
            print(name, "ok", got)
    print("\n用例数：%d，失败：%d" % (len(cases), fail))
    sys.exit(1 if fail else 0)


if __name__ == "__main__":
    main()
