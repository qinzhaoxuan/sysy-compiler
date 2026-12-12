# SysY 编译器

从 SysY 源码（C 的子集）编译到 **MIPS 汇编**与 **LLVM IR** 的教学级编译器。Java 8 实现，5,998 行 / 37 个源文件，无第三方依赖。

词法分析 → 递归下降语法分析 → 语义检查 → LLVM 风格内存 IR → 常量折叠 → 双目标代码生成，全流程跑通并通过课程平台评测。

## 项目概况

| 项 | 内容 |
|---|---|
| 源语言 | SysY：`int` / `char`、一维数组、函数、`switch`、`static`、`printf` |
| 实现语言 | Java 8，不使用第三方库 |
| 中间表示 | LLVM 风格**内存 IR**（16 个类，非 SSA），可输出 LLVM IR 文本 |
| 目标代码 | MIPS 汇编（MARS 系统调用），`config.json` 中 `objectCode = MIPS` |
| 规模 | 5,998 行 / 37 个文件 |
| 文档 | `DESIGN.md`（v1.2，含 ADR 决策记录）、`GUIDE.md`、`AST_TO_IR.md`、`CODEGEN_ARCHITECTURE.md` |

代码分布：

| 阶段 | 包 | 行数 |
|---|---|---|
| 词法 | `sysy/lexer` | 427 |
| 语法 | `sysy/parser` | 1,320 |
| 语义 | `sysy/semantic` | 1,013 |
| 中端 | `sysy/ir` + `sysy/opt` | 2,165 |
| 后端 | `sysy/codegen` | 637 |
| 公共 + 入口 | `sysy/common` + `Compiler.java` | 436 |

## 快速开始

```bash
javac -encoding UTF-8 -d out -sourcepath . Compiler.java
java -cp out Compiler -v            # 读取当前目录下的 testfile.txt
```

已在 JDK 8 下验证：编译 0 错误，对 `testfile.txt` 可正常产出 `symbol.txt` / `llvm_ir.txt` / `mips.txt`。

输出规则：

- **有错误** → 只写 `error.txt`，每行 `行号 类别码`（类别码 a–n），不做代码生成
- **无错误** → 写 `symbol.txt`（每行 `作用域编号 名字 类型`）、`llvm_ir.txt`、`mips.txt`

每次运行会先删除这四个旧文件，避免连跑多个样例时读到上一轮的结果。

命令行参数都可省略（平台评测不传参数）：

| 参数 | 作用 |
|---|---|
| `--input <文件>` / `-i <文件>` | 指定输入，默认 `testfile.txt` |
| `--verbose` / `-v` | 打印写出的文件摘要 |
| `--opt` / `-O1` / `-O` | 开启局部常量折叠 |
| `-O2` | 目前等同 `-O1`（预留扩展点） |
| `-O0` | 关闭优化（默认） |

## 编译流程

```
testfile.txt
    │ Lexer
    ▼
List<Token>
    │ Parser（递归下降，一条产生式一个方法）
    ▼
ASTNode
    │ SemanticAnalyzer（分层符号表 + 检查 + 标注）
    ▼
ASTNode（节点上带 symbol 标注）
    │ IrBuilder（AST → 内存 IR）
    ▼
IrModule ──► Optimizer（-O1 常量折叠）──► IrVerifier（结构自检）
                                              ├──► LlvmEmitter ──► llvm_ir.txt
                                              └──► MipsEmitter ──► mips.txt
```

两条失败路径的处理方式不同：

- **前端有错误**：三个阶段仍然全部跑完再统一输出，保证一次把错误报全；不进入中端
- **中端抛异常**（内部 bug）：两个目标文件都不写，只在 stderr 报错——宁可评测失败，也不产出半成品

## 目录结构

```
sysy-compiler/
├── Compiler.java             主类（默认包）：读文件 → 五阶段 → 写输出
├── sysy/                     其余代码按包分目录
│   ├── common/               跨阶段共用
│   │   ├── ErrorCode.java    错误类别码 a–n 的枚举（14 项）
│   │   ├── CompileError.java 一条错误（行号 + 类别码）
│   │   ├── Diagnostics.java  错误收集、消融开关、"每行至多一条"、排序输出
│   │   └── TypeName.java     取值类型常量 int/char/int[]/char[]/void
│   ├── lexer/                词法分析（427 行）
│   │   ├── Lexer.java        扫描器：注释、常量、记号
│   │   ├── Token.java        记号（类型 + 原文 + 行号）
│   │   ├── TokenType.java    终结符常量
│   │   ├── KeywordTable.java 关键字表（新增关键字的位置）
│   │   └── OperatorTable.java 运算符 / 界符表（新增运算符的位置）
│   ├── parser/               语法分析（1,320 行）
│   │   ├── Parser.java       递归下降，745 行
│   │   ├── ASTNode.java      语法树节点（含 opTokens / symbol 标注）
│   │   └── AstType.java      节点类型与语句形态常量（新增文法节点的位置）
│   ├── semantic/             语义分析（1,013 行）
│   │   ├── SemanticAnalyzer.java 符号表登记 + 检查 + AST 标注，814 行
│   │   ├── Symbol.java       符号表条目（类型信息 + 常量值 / 数组长度）
│   │   └── SymbolTable.java  分层作用域符号表
│   ├── ir/                   中间表示（16 个类，1,992 行）
│   │   ├── IrType / IrValue / IrInstruction / IrBasicBlock / IrFunction / IrModule
│   │   ├── IrBuilder.java    AST → IR，955 行（表达式、短路、switch、printf 展开）
│   │   ├── ConstEvaluator.java 常量表达式求值
│   │   └── IrVerifier.java   类型 / 控制流自检，198 行
│   ├── opt/                  优化框架（173 行）
│   │   ├── IrPass.java       统一 pass 接口
│   │   ├── Optimizer.java    按 -O 级别组装 pass
│   │   └── ConstantFoldingPass.java 局部常量折叠
│   └── codegen/              目标代码生成（637 行）
│       ├── LlvmEmitter.java  内存 IR → llvm_ir.txt，214 行
│       └── MipsEmitter.java  内存 IR → mips.txt，423 行
├── submit/                   提交给评测平台的拍平版（37 个类，包名已去掉）
├── tools/                    回归脚本与用例
│   ├── make_submission.py    由 sysy/ 生成 submit/
│   ├── mutation_sweep.py     错误恢复变异扫描
│   ├── run_codegen_tests.py  代码生成回归（81 个用例）
│   ├── run_llvm_jit_tests.py LLVM IR 语义回归（18 个用例，需 llvmlite）
│   ├── codegen_tests/        带期望输出的代码生成用例
│   ├── jit_tests/            无 I/O、直接返回结果的 LLVM 语义用例
│   └── samples/*.sy          扫描用的正确样例
├── DESIGN.md                 整体设计文档（v1.2）
├── GUIDE.md                  项目导读与新增文法操作指南
├── AST_TO_IR.md              AST → IR 降低的详细说明
├── CODEGEN_ARCHITECTURE.md   代码生成架构
├── testfile.txt              运行输入（样例）
└── config.json               平台配置（Java / MIPS），提交时要带上
```

主类 `Compiler` 没有包声明（平台要求主类在最外层），`sysy/` 下的类各按包组织；`tools/make_submission.py` 拍平时会把包名一并去掉，使所有类同处默认包。

## 中间表示

设计成**内存 IR** 而不是 SSA，是个有意的取舍：

- SysY 有可变数组、指针、全局变量，做 SSA 就要引入 `phi` 与 mem2reg，复杂度远超收益
- 内存 IR 能一对一映射到 MIPS 栈帧，后端实现直接、正确性容易验证
- 每个局部变量 `alloca` 在入口块，读写走 `load` / `store`，不存在"值在寄存器还是栈上"的二义性

`IrVerifier` 在代码生成前检查五类不变量，把错误挡在下游之前：

1. 全局变量与函数不重名
2. 全局初始化长度与声明类型一致
3. 函数有返回类型与入口块
4. 形参索引从 0 连续、类型非 void
5. 基本块非空、终结指令位于末尾、`alloca` 只在入口块

## 代码生成

**双目标，同一份 IR。** `LlvmEmitter` 与 `MipsEmitter` 都从 `IrModule` 降低，MIPS 不回头解析 LLVM 文本——这样 IR 层的目标无关性才是被真正验证过的，而不是嘴上说的。

- **LLVM IR**（214 行）：按评测机说明使用**类型化指针**（`i8*` / `i32*`）而非新版 opaque `ptr`，运行时库只做声明。额外用 `IrVerifier` 检查内部类型一致，避免"新版 LLVM 能过、旧版报错"
- **MIPS**（423 行）：采用"全部值落在栈帧"的保守策略——每个临时值、局部变量、形参各占一个栈槽，指令间不跨调用保留寄存器。`$sp` / `$fp` 建立帧，`$ra` 存返回地址，前 4 个实参走 `$a0`–`$a3` 后溢出到栈，计算时临时用 `$t0` / `$t1`
- **不链接 libsysy**，I/O 全部用 MARS 系统调用：`get_int=5`、`get_char=12`、`get_string=8`、`put_int=1`、`put_char=11`、`put_string=4`，正常返回 `10`、`exit2` 为 `17`

**优化接口**：`IrPass` 是统一的 pass 接口，`Optimizer` 按级别组装。当前只实现了局部常量折叠（`ConstantFoldingPass` + `ConstEvaluator`），`-O2` 暂时等同 `-O1`，死代码删除、mem2reg、循环优化都留了扩展点。所有优化输出都必须通过 `run_codegen_tests.py --opt-diff`，即 `-O1` 与 `-O0` 的程序输出完全一致。

## 回归测试

```bash
python tools/mutation_sweep.py                  # 错误恢复变异扫描（改文法后必跑）
python tools/run_codegen_tests.py               # 81 个用例：LLVM 校验 + MARS 运行
python tools/run_codegen_tests.py --opt-diff    # 追加要求 O0 / O1 输出一致
python tools/run_codegen_tests.py t1.sy t5.sy   # 只跑指定用例
python tools/run_llvm_jit_tests.py              # 18 个 LLVM 语义用例（需 pip install llvmlite）
```

依赖 JDK 8+ 与 MARS 4.5。MARS 是第三方模拟器，**不在本仓库内**，需自行下载 `Mars4_5.jar` 放入 `tools/mars/`（`.gitignore` 已排除该目录）。

## 错误处理的两条约定

作业文档保证"每一行中最多只有一个错误"，所以：

1. **解析出错后不能连锁**。`expect` 失败时只报错、不消费记号；可选成分（`[FuncFParams]`、`[FuncRParams]`、`return` 的 `[Exp]`）先判断首记号能否开启它，不能开启就不解析——否则会把后面的 `}` 当表达式吃掉，一次错误变成几十条
2. **同一行只留一条**。语义分析同一行只保留最先发现的一条（`Diagnostics.addSemantic`）；已经有词法 / 语法错误的行不再报语义错误（`NO_SEMA_ON_SYNTAX_LINE`）

诊断消融开关都在 `Diagnostics` 顶部：`REPORT_LEXER` / `REPORT_PARSER` / `REPORT_SEMA`、`BLOCK_SEMA_CODES`、`ONLY_FIRST_ERROR`、`NO_SEMA_ON_SYNTAX_LINE`。

## 新增一条文法要改哪里

以"增加 `do { } while(cond);`"为例，按顺序改：

1. **终结符**：`TokenType` 加 `DOTK`；`KeywordTable` 加 `KEYWORDS.put("do", TokenType.DOTK)`。词法器不用动
2. **节点类型**：`AstType` 加节点常量（若有形态区分，再加到语句形态常量）
3. **语法**：在 `Parser` 里照相邻产生式写 `parseDoStmt()`，挂到父产生式；可选成分用 `expect` + `canStartExp()` 的写法，保持错误恢复不连锁
4. **语义**：需要检查就在 `SemanticAnalyzer.analyzeStmt` 按 `stmt.kind` 加分支；要引入新类型则改 `TypeName` 与 `Symbol`。**不需要检查就跳过**
5. **错误码**：新的错误类别在 `ErrorCode` 加枚举
6. **验证**：跑 `mutation_sweep.py` 确认错误恢复没被破坏，再补一个覆盖新文法的正确样例

## 取舍（不是 bug）

- **g 类错误只看函数体最后一条语句是不是 `return`**，不做控制流分析。文法说明只要求"考虑函数末尾是否存在 return"，因此 `int f(){ if(x){return 1;} else {return 2;} }` 会报 g；文档保证测试程序里有返回值的函数末尾一定显式 `return`，所以不会误报真实用例
- **删掉一个 `;` 可能无法察觉**：若下一行恰好以 `;` 开头（那个分号被当作本条语句的分号消费），或删掉的是整行空语句，程序仍然合法，任何编译器都判不出来——`mutation_sweep.py` 会跳过这两类
- **关系 / 相等表达式的结果类型取操作数类型**：文法里 `Exp → AddExp`，关系与逻辑运算只能出现在 `Cond` 中，不参与赋值 / 传参的类型检查，所以这样取不会出错
- **MIPS 不做寄存器分配**：每个值一个栈槽，正确性优先，代码体积偏大。这是为后续优化预留的替换点——`sysy/opt` 的 pass 框架与 `MipsEmitter` 的槽位分配都可替换
- **`switch` 保留 C 风格贯穿**；**`printf` 先求值全部实参**，再按格式串展开成 `put_*` 调用

## 版本

源码是课程实验的**最终快照**（2026-12-06），对应 `DESIGN.md` 的 v1.2。四个实验阶段各自留下过一份工程副本，本仓库取最后一份。

| 版本 | 时间 | 内容 |
|---|---|---|
| v0.1 | 编码前 | 总体架构、前端（词法 / 语法 / 语义）设计与错误处理策略 |
| v1.0 | 2026-10 | 前端完成：词法、递归下降语法分析、分层符号表与语义检查，输出 `error.txt` / `symbol.txt` |
| v1.1 | 2026-11 | 中端与后端：LLVM 风格内存 IR、常量求值 / 折叠、LLVM IR 与 MIPS 双后端、回归脚本 |
| v1.2 | 2026-12 | 文档与代码对齐：补全目录结构、中端与后端说明、真实行数，删除本地绝对路径 |

文档与源码不一致时以源码为准——`DESIGN.md` 写的是设计意图，`AST_TO_IR.md` 与 `CODEGEN_ARCHITECTURE.md` 按实际代码描述。

## 相关文档

| 文档 | 内容 |
|---|---|
| [DESIGN.md](DESIGN.md) | 完整设计：阶段契约、模块划分、代码生成方案、ADR 决策记录 |
| [GUIDE.md](GUIDE.md) | 项目导读：建议阅读顺序、文件地图、跟一个程序走一遍、新增文法操作手册 |
| [AST_TO_IR.md](AST_TO_IR.md) | AST → 内存 IR 的降低规则逐条说明 |
| [CODEGEN_ARCHITECTURE.md](CODEGEN_ARCHITECTURE.md) | 代码生成架构：栈帧布局、指令选择、双后端差异 |
