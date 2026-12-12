# SysY 编译器设计文档

| 项目 | 内容 |
|---|---|
| 实验 | 2026 编译技术实验：SysY 语言编译器 |
| 源语言 | SysY（C 语言子集：`int` / `char`、一维数组、函数、`switch`、`static` 等） |
| 实现语言 | Java 8，不使用第三方库 |
| 中间代码 | LLVM IR 文本（`llvm_ir.txt`，类型化指针） |
| 目标代码 | MIPS 汇编（`mips.txt`；`config.json` 中 `objectCode = MIPS`，MARS 系统调用） |
| 工程规模 | 5,998 行 Java，37 个源文件（7 个包） |
| 文档版本 | v1.2，2026-12-12 |
| 当前进度 | 词法、语法、语义、中间代码生成、常量折叠、LLVM IR 输出、MIPS 后端全部完成；进阶优化（mem2reg / CSE / LICM）为扩展点 |

**版本历史**

| 版本 | 日期 | 说明 |
|---|---|---|
| v0.1 | 编码前 | 总体架构、前端词法/语法/语义设计、错误处理策略 |
| v1.0 | 2026-10-22 | 前端实现完成；补充中端 IR、优化、LLVM 输出设计与实现状态 |
| v1.1 | 2026-11-18 | 实现 LLVM 风格内存 IR、常量求值/折叠、LLVM IR emitter、MIPS 后端与回归测试 |
| v1.2 | 2026-12-12 | 与源码逐项核对：修正工程路径与规模、附录 G 索引补全、附录 H 补 MIPS 与 IR 自校验条目 |

> **文档定位。** 本文档是编译器的设计基线，最初按“编码之前先写设计”的方式编写，随后在每个实验阶段完成后补充实现状态。它描述的是**应该怎样实现、模块之间遵守什么契约、为什么这样取舍**，不是代码的使用说明；使用说明见 `README.md`。
>
> 读代码前先读本文档的对应章节，可以避免把“当前实现中的临时做法”误认为“设计意图”。

**阅读路线**

- 第一次读代码、准备新增文法：先读配套的 `GUIDE.md`（项目导读与新增文法操作指南）；
- 只关心前端：读第 2 章、第 4–6 章；
- 理解中间代码与优化：先读 2.4、6.11，再读第 7–9 章（实现细节见 `AST_TO_IR.md`、`CODEGEN_ARCHITECTURE.md`）；
- 准备提交/排查平台差异：读 10–11 章、附录 A/C/E；
- 评审设计取舍：读第 12 章的 ADR 表。

**状态标记**

| 标记 | 含义 |
|---|---|
| ✅ | 已按本节设计实现，并通过现有回归 |
| 🚧 | 已完成设计，代码尚未实现 |
| ⚠️ | 已知限制或有意的取舍，不是待修 bug |
| 💡 | 备选方案或后续可选增强 |

**约定**

- “必须”表示接口或正确性上不可违反的约束；“应当”是默认做法；“可以”是可选项。
- 文中路径均相对于工程根目录。
- 设计变更流程：**先改文档，再改代码**。代码与文档不一致时，先判断哪一边表达了真实意图，再同步修正另一边；不允许长期存在“文档说 A、代码做 B”的状态。

---

## 0. 设计原则

1. **正确性优先于优化。** 前端宁可少优化，也不能多报错；中端/后端宁可生成保守的代码，也不能改变程序的可观察行为。
2. **一个阶段只做一件事。** 词法只产记号，语法只产语法树，语义只做名字/类型检查与标注，中端只产 IR，优化只改 IR，后端只负责 IR → 目标文本。阶段之间不互相“顺手”修改对方的数据。
3. **诊断质量是前端的第一指标。** 平台规则是“报对第一个错误得 60%，其余错误平分 40%，多报/错报每个扣 10%”，所以“不连锁、不重复、行号正确”比“检查项多”更重要。
4. **输出必须确定性。** 同样的输入必须得到逐字节相同的 `error.txt` / `symbol.txt` / IR；遍历 `HashMap` 时不能依赖其迭代顺序，IR 临时值和基本块编号必须按固定顺序分配。
5. **优化必须可关闭、可验证。** 每个优化 pass 都能单独关闭；`-O0` 与优化后的程序在测试集上必须输出一致。
6. **平台约束优先。** Java 8、默认包提交、无第三方库、单文件输入输出；这些约束高于代码风格偏好。

---

## 1. 项目目标与范围

### 1.1 目标

- **前端正确性**：对合法 SysY 程序，完成词法/语法/语义检查并生成 `symbol.txt`；对非法程序，按文法说明输出 `error.txt`，每行“行号 类别码”。
- **中端正确性**：在不改变语义的前提下，把 AST 降低为可分析的中间表示，为优化和目标代码生成提供统一接口。
- **中间代码正确性**：生成能被 LLVM 工具链接受、能与 `libsysy.ll` 链接并正确运行的 LLVM IR（`llvm_ir.txt`）。
- **目标代码正确性**：从同一份内存 IR 生成能在 MARS 上汇编/运行、用系统调用完成 I/O 的 MIPS 汇编（`mips.txt`）。
- **可维护性**：用表驱动、单一扩展点、明确的分层依赖来控制新增文法/新增优化的成本。
- **可测试性**：每个阶段都有确定性产物和可自动化的回归手段；错误恢复、优化正确性都有专门测试。
- **性能**：编译时间对课程规模程序保持线性或近线性；生成的代码在常见循环/数组/函数调用场景下不因“完全未优化”而明显退化。

### 1.2 源语言范围

SysY 是 C 的子集，本编译器需要覆盖：

- **类型**：32 位有符号 `int`、8 位无符号 `char`、一维数组 `int[]` / `char[]`、`void`（仅函数返回类型）。
- **声明**：全局/局部变量、常量、`static` 局部变量；一维数组；带初始化或不带初始化；字符串初始化 `char[]`。
- **函数**：返回 `int` / `char` / `void`；参数为 `int` / `char` / 一维数组；支持递归；数组参数按起始地址传递。
- **语句**：赋值、表达式语句、语句块、`if/else`、`while`、`switch/case/default`（含 C 风格贯穿）、`break`、`continue`、`return`、`printf`。
- **表达式**：算术 `+ - * / %`、关系 `< > <= >=`、相等 `== !=`、逻辑 `! && ||`（短路求值）、显式类型转换 `(int)` / `(char)`、函数调用、数组下标。
- **运行时库**：`get_int`、`get_char`、`get_string`、`put_int`、`put_char`、`put_string`、`printf`；前六个按固定签名直接调用，`printf` 在代码生成时展开为 `put_*`。

### 1.3 约束

- 输入固定为工作目录下的 `testfile.txt`；输出按阶段推进：有错时写 `error.txt`，无错时写 `symbol.txt`，随后追加 `llvm_ir.txt` 与 `mips.txt`。
- 提交物是**所有 `.java` 平铺在同一层、没有 `package` 声明**的目录，主类必须仍叫 `Compiler`。本地分包只是阅读方便，提交前由 `tools/make_submission.py` 拍平。
- Java 8 语法/API；不能依赖外部 jar。
- 文法说明保证：
  - 每一行中最多只有一个错误；
  - 不会出现导致语法树无法正确建立的错误；
  - 测试程序只涉及错误表列出的错误形式。
- 有错误的源程序完成语义分析后**不再进行中间代码生成**。

### 1.4 非目标

明确不做的事情，避免范围蔓延：

- 多维数组、指针、结构体、浮点、预处理器、`typedef`、多文件分别编译。
- 完整的 C 语义（例如未定义行为的精确定义、位域、可变参数）。
- 生产级优化（向量化、复杂别名分析、跨文件优化）。
- 寄存器分配与指令调度：MIPS 后端当前把每个值放在栈槽，先保证正确性；后续优化竞赛再补。
- 调试信息（DWARF）、异常处理、垃圾回收。

---

## 2. 总体架构

### 2.1 编译流水线

```
testfile.txt
    │
    ▼
┌─────────┐   List<Token>   ┌─────────┐    AST     ┌──────────────────┐
│  Lexer  │ ──────────────► │ Parser  │ ─────────► │ SemanticAnalyzer │
└─────────┘                 └─────────┘            └──────────────────┘
                                                          │
                                       SymbolTable + 标注后的 AST（标注见 6.11）
                                                          │
                                                          ▼
                                                   ┌────────────┐
                                                   │ IrBuilder  │
                                                   └────────────┘
                                                          │  IrModule（类型化三地址码 + CFG）
                                                          ▼
                                                   ┌────────────┐
                                                   │ Optimizer  │  pass pipeline（可关闭，默认 -O0）
                                                   └────────────┘
                                                          │  优化后的 IrModule
                                                          ▼
                                                   ┌────────────┐
                                                   │ IrVerifier │  类型/控制流自检
                                                   └────────────┘
                                                          │
                                        ┌─────────────────┴─────────────────┐
                                        ▼                                   ▼
                                 ┌────────────┐                      ┌────────────┐
                                 │ LlvmEmitter│                      │ MipsEmitter│
                                 └────────────┘                      └────────────┘
                                        │                                   │
                                        ▼                                   ▼
                                   llvm_ir.txt                          mips.txt
```

**旁路：诊断信息。** 词法、语法、语义三个阶段都把错误写入同一个 `Diagnostics`；驱动在语义分析后统一判断：

- `diagnostics.hasErrors()` 为真 → 只写 `error.txt`，不进入 IR/优化/目标代码；
- 为假 → 写 `symbol.txt`、`llvm_ir.txt`、`mips.txt`。

### 2.2 阶段与产物

| 阶段 | 输入 | 输出 | 主要错误码 | 状态 |
|---|---|---|---|---|
| 词法分析 | 源字符串 | `List<Token>` | a | ✅ |
| 语法分析 | 记号序列 | `ASTNode`（CompUnit 根） | i/j/k | ✅ |
| 语义分析 | AST | `SymbolTable` + 诊断（中端标注见 6.11） | b–h、l–n | ✅ |
| 中端准备 | AST + 语义信息 | 运算符/符号/常量标注 | — | ✅ |
| 中间代码生成 | 标注后的 AST | `IrModule`（LLVM 风格内存 IR） | 内部错误 | ✅ |
| 代码优化 | `IrModule` | `IrModule` | 内部错误 | ✅（常量折叠；框架可扩展） |
| LLVM IR 输出 | 优化后的 IR | `llvm_ir.txt`（类型化指针） | 内部错误 | ✅ |
| MIPS 后端 | 优化后的 IR | `mips.txt`（MARS 系统调用） | 内部错误 | ✅ |
| 驱动/输出 | 各阶段产物 | `error.txt` / `symbol.txt` / `llvm_ir.txt` / `mips.txt` | — | ✅ |

### 2.3 工程结构与依赖规则

当前工程（仓库根目录，5,998 行 / 37 个源文件）：

```
sysy-compiler/
├── Compiler.java                 主类（第一层、默认包）：读文件 → 各阶段 → 输出
├── sysy/
│   ├── common/                   各阶段共用
│   │   ├── CompileError.java
│   │   ├── Diagnostics.java
│   │   ├── ErrorCode.java
│   │   └── TypeName.java
│   ├── lexer/
│   │   ├── Lexer.java
│   │   ├── Token.java
│   │   ├── TokenType.java
│   │   ├── KeywordTable.java
│   │   └── OperatorTable.java
│   ├── parser/
│   │   ├── Parser.java
│   │   ├── ASTNode.java
│   │   └── AstType.java
│   ├── semantic/
│   │   ├── SemanticAnalyzer.java
│   │   ├── Symbol.java
│   │   └── SymbolTable.java
│   ├── ir/                       IR 数据结构（16 个类）、IrBuilder、ConstEvaluator、IrVerifier
│   ├── opt/                      IrPass 接口、Optimizer、ConstantFoldingPass
│   └── codegen/                  LlvmEmitter（LLVM IR 文本）、MipsEmitter（MIPS 汇编）
├── submit/                       平台提交用的拍平目录（由 make_submission.py 生成）
├── tools/
│   ├── make_submission.py        拍平提交目录
│   ├── mutation_sweep.py         错误恢复回归扫描
│   ├── run_codegen_tests.py      代码生成回归（LLVM 校验 + MARS）
│   ├── run_llvm_jit_tests.py     LLVM IR JIT 语义回归
│   ├── codegen_tests/ jit_tests/ 回归用例（81 / 18）
│   └── samples/*.sy
├── config.json
├── testfile.txt
├── README.md                     运行与仓库说明
├── DESIGN.md                     本文档
├── GUIDE.md                      项目导读与新增文法指南
├── AST_TO_IR.md                  AST → IR 实现说明
└── CODEGEN_ARCHITECTURE.md       中端与双后端实现架构
```

> `tools/mars/Mars4_5.jar`（第三方 MARS 模拟器）不在仓库内，运行代码生成回归前需自行下载放入。

**依赖方向必须单向：**

```
common ← lexer ← parser ← semantic ← ir ← opt ← codegen
```

- `common` 不依赖任何其它包；
- `lexer` 只依赖 `common`；
- `parser` 只依赖 `lexer` / `common`；**例外**：`ASTNode` 有一个 `Symbol symbol` 标注字段
  （语义阶段填写，见 6.11.2），因此 parser 在类型上引用了 `semantic.Symbol`。这是有意的
  取舍：比在中端重建作用域更可靠；拍平提交后都在默认包，不影响平台。
- `semantic` 依赖 `parser` / `lexer`（取 `TokenType` 判断字符常量）/ `common`；
- `ir` 依赖 `parser`（AST）与 `semantic`（符号/类型标注），**不依赖** `codegen`；
- `opt` 只依赖 `ir`；
- `codegen` 只依赖 `ir`；
- 任何包都不依赖驱动 `Compiler`。

这样做的目的：前端可以在没有中端的情况下单独提交（当前阶段），中端可以在没有 LLVM 文本细节的情况下单独测试，优化可以完全用 IR 做差分。

### 2.4 阶段接口契约

各阶段的公开入口保持“小接口、纯数据”：

```java
// 已实现
List<Token> tokens = new Lexer(source, diagnostics).tokenize();
ASTNode compUnit   = new Parser(tokens, diagnostics).parseCompUnit();
new SemanticAnalyzer(diagnostics).analyze(compUnit);
if (!diagnostics.hasErrors()) {
    IrModule module = new IrBuilder(compUnit).build();
    Optimizer.optimize(module, optLevel);
    IrVerifier.verify(module);
    String llvm = new LlvmEmitter().emit(module);   // → llvm_ir.txt
    String mips = new MipsEmitter().emit(module);   // → mips.txt
}
```

约束：

- 阶段对象不直接读写文件（只有 `Compiler` 做 I/O），方便测试时把输入/输出重定向到内存；
- 用户错误只通过 `Diagnostics` 报告，不用异常控制流程；
- 阶段内部不变量被破坏（例如语义阶段已保证的符号在中端找不到）属于**编译器 bug**，抛出内部异常并在 stderr 给出定位信息，**不写出半成品目标文件**；
- 各阶段产物尽量不可变；优化阶段可以原地修改 IR，但必须维护 IR 不变量并通过 `IrVerifier`。

### 2.5 错误处理总策略

这一节是全编译器的“诊断宪法”，后续任何阶段都不得违反。

1. **每行至多一条错误。** 语义阶段同一行只保留最先发现的一条（`Diagnostics.addSemantic`）；输出时对完全相同的 `(行号, 错误码)` 去重。
2. **语法分析不得连锁。** `expect` 失败只报错、不消费记号；可选成分先用 `canStartExp()` 等判断首记号能否开启；语句级试探（赋值 vs 表达式语句）要能回滚位置、输出和已报错误。
3. **词法/语法错误行不再报语义错误。** 语法树已不可信，同行的语义“连锁错误”属于多报（`NO_SEMA_ON_SYNTAX_LINE`）。
4. **行号取“能断定出错的第一处”。** `i/j/k` 报缺失终结符前一个记号所在行；语义错误报相关标识符/关键字/`return`/`}` 的行；具体见第 6 章和附录 A。
5. **有错就不生成代码。** 驱动在语义分析后做唯一一次 gate；中端不负责“尽量生成”。
6. **输出顺序确定。** `merged()` 按行号稳定排序；同一行保持收集顺序；不依赖哈希迭代顺序。

### 2.6 输出选择

当前实现（代码生成提交）：

| 条件 | 输出 |
|---|---|
| 有任意错误 | 只写 `error.txt`（每行 `行号 类别码`），不写任何目标代码 |
| 无错误 | `symbol.txt` + `llvm_ir.txt` + `mips.txt` |

说明：

- `symbol.txt` 保留语义分析阶段的输出，方便调试；平台评测只关心目标文件时多余文件无影响；
- `llvm_ir.txt` 是中间代码（按 `LLVM题目说明.txt` 使用类型化指针，运行时库仅声明）；
- `mips.txt` 是 MIPS 目标代码（MARS 系统调用），由同一份内存 IR 生成；
- 优化开关 `--opt/-O1/-O2` 只影响 IR/目标代码内容，不改变程序可观察行为。

输出文件名集中在 `Compiler` 顶部的常量里，避免平台要求变化时到处改。`llvm_ir.txt` 是当前假设的名称；若课程平台要求 `output.ll` / `llvm_ir.ll`，只改一个常量。

---

## 3. 通用基础设施

### 3.1 `Token` 与记号类型

`Token` 是三个阶段共享的最小数据单位：

| 字段 | 含义 |
|---|---|
| `type` | 记号类型，取 `TokenType` 中的常量 |
| `value` | 原文（标识符、数字、字符/字符串字面量、运算符原文） |
| `lineNum` | 1 起始的行号 |

`TokenType` 用 `public static final String` 常量而不是 Java `enum`，原因：

- 解析器大量使用 `String` 比较，写起来短；
- 新增终结符只需要加一行常量，不需要改 `switch` 的穷举；
- 代价是编译期类型安全较弱；通过“只在 `TokenType`/`KeywordTable`/`OperatorTable` 三处写字面量”的纪律来弥补。

关键字与运算符分别放在 `KeywordTable` / `OperatorTable` 的静态表中：

- 新增关键字：`KeywordTable.KEYWORDS.put("do", TokenType.DOTK)`；
- 新增双字符运算符：`OperatorTable.TWO_CHAR.put("+=", ...)`；
- 新增单字符运算符/界符：`OperatorTable.ONE_CHAR.put('@', ...)`；
- 只写一半的 `&` / `|` 放在 `SINGLE_OF_PAIR`，由词法器特殊处理（见 4.6）。

### 3.2 错误码 `ErrorCode`

`ErrorCode` 是枚举，每个常量携带输出用的字母码：

| 阶段 | 错误码 | 含义（详见附录 A） |
|---|---|---|
| 词法 | a | 非法符号（单独的 `&` / 竖线等） |
| 语法 | i / j / k | 缺 `;` / 缺 `)` / 缺 `]` |
| 语义 | b | 名字重定义 |
| 语义 | c | 未定义的名字 |
| 语义 | d | 函数实参个数不匹配 |
| 语义 | e | 类型不匹配（最广的一类） |
| 语义 | f | `return` 与函数返回类型不匹配 |
| 语义 | g | 有返回值函数缺少 `return` |
| 语义 | h | 修改常量 |
| 语义 | l | `printf` 格式符与表达式个数不匹配 |
| 语义 | m | 非循环块中的 `break` / `continue` |
| 语义 | n | `switch` 中 `case` 重复或多个 `default` |

新增错误码的步骤：在 `ErrorCode` 加枚举常量 → 在产生该错误的地方调用 `diagnostics.addXxx` → 补测试。输出格式自动带上字母码。

### 3.3 `CompileError` 与 `Diagnostics`

`CompileError` 只保存 `(lineNum, code)`，`toString()` 生成 `error.txt` 的一行。

`Diagnostics` 是三个阶段的共享错误收集器，内部按来源分成三个列表：

```java
List<CompileError> lexerErrors;
List<CompileError> parserErrors;
List<CompileError> semaErrors;
```

关键行为：

- `addLexer` / `addParser`：直接追加；同一错误可能被重复收集，输出阶段去重。
- `addSemantic`：**同一行只保留第一条**。语义检查点很多（一个表达式可能被多处判定），先到先得可以避免同一行多报。
- `parserMark()` / `parserRollbackTo(mark)`：语法分析做试探解析时，记录/撤销试探期间产生的解析错误。
- `hasErrors()`：只看三个列表是否为空，**不受消融开关影响**；它决定输出 error 还是 symbol/IR。
- `merged()`：
  1. 按消融开关过滤；
  2. `NO_SEMA_ON_SYNTAX_LINE` 为真时，丢弃与词法/语法错误同行的语义错误；
  3. 按行号稳定排序；
  4. 去掉相邻且完全相同的 `(行号, 错误码)`；
  5. `ONLY_FIRST_ERROR` 为真时只留第一条（诊断实验用）。

**消融开关**（`Diagnostics` 顶部，正式提交保持默认值）：

| 开关 | 作用 |
|---|---|
| `REPORT_LEXER` / `REPORT_PARSER` / `REPORT_SEMA` | 关闭某一阶段的输出 |
| `BLOCK_SEMA_CODES` | 例如 `"ef"`，屏蔽指定语义错误码 |
| `ONLY_FIRST_ERROR` | 只输出行号最小的一条，验证“第一个错误”是否报对 |
| `NO_SEMA_ON_SYNTAX_LINE` | 控制是否抑制语法错误行上的语义错误 |

这些开关是**编译期常量**，不是运行时参数；调试时改常量、重新编译、看平台分数变化，用来反推参考实现包含哪类错误。

### 3.4 类型名 `TypeName`

`TypeName` 定义语义分析使用的 5 种**取值类型**：

```java
INT      = "int"
CHAR     = "char"
INT_ARR  = "int[]"
CHAR_ARR = "char[]"
VOID     = "void"
```

注意与 `symbol.txt` 的**符号类型名**区分：后者由 `Symbol.typeName()` 根据声明信息拼出，例如 `Int`、`ConstInt`、`IntArray`、`StaticCharArray`、`IntFunc`、`VoidFunc`。两套名字用途不同，不能混用：

- `TypeName` 用于类型检查、表达式类型推导、IR 类型映射；
- `Symbol.typeName()` 只用于 `symbol.txt` 的输出，必须严格匹配平台要求。

### 3.5 `Symbol` 与 `SymbolTable`

`Symbol` 用结构化字段保存声明信息，而不是解析类型名字符串：

| 字段 | 含义 |
|---|---|
| `name` | 标识符 |
| `lineNum` | 声明行 |
| `scopeId` | 作用域编号（插入时由符号表填写） |
| `baseType` | `int` / `char`；函数为 `null` |
| `isConst` / `isStatic` / `isArray` / `isFunc` | 声明修饰 |
| `returnType` | 函数返回类型 |
| `paramTypes` | 函数形参取值类型列表 |

`SymbolTable` 是**栈式分层作用域**：

- 全局作用域编号固定为 1；
- 每次 `enterScope()` 分配一个新编号（递增，不回收），`exitScope()` 弹出；
- `lookupLocal(name)` 只看当前层，用于 b 类重定义；
- `lookup(name)` 由内向外逐层查找，内层遮蔽外层，用于 c/e 类检查；
- `insert(s)` 在当前层插入并覆盖 `s.scopeId`；同层同名返回 `false`，调用方报 b；
- `allSymbols` 按声明顺序保留所有插入成功的符号，供 `symbol.txt` 输出；`getSortedSymbols()` 按 `scopeId` 稳定排序（同作用域保持声明顺序）。

**作用域规则**（与文法说明一致）：

- 全局声明从声明处到文件结尾可见；全局变量/常量/函数不能重名（即使类型不同）。
- 函数形参与函数体**顶层**声明处于同一作用域；嵌套 `Block` 才进入新作用域。
- 局部变量可以遮蔽外层同名变量；同一 `Block` 内不能重名。
- 不同作用域下变量名可以与函数名相同。

### 3.6 源码位置约定

- 行号从 1 开始，换行符使 `lineNum++`；块注释内的换行同样计数。
- `i/j/k`：报“缺少某终结符”时，行号取**该终结符前一个记号**所在行（`prevLine()`）。
- 语义错误：取能断定出错的最左记号行（`firstLine()` 递归找子树最左 token）。
- g 类错误：报函数体结尾 `}` 所在行（`Block.endLine`）。
- 行号未知（≤0）的语义错误直接丢弃，避免输出 `0 e`。

### 3.7 确定性规则

- `symbol.txt` 的输出顺序由 `scopeId` + 插入顺序决定，不能用 `HashMap` 的迭代顺序。
- 诊断输出按行号稳定排序。
- IR 临时值、基本块、字符串常量、静态局部变量的编号必须按固定遍历顺序分配。
- 优化 pass 不得依赖 `HashMap`/`HashSet` 的迭代顺序；需要顺序时用 `ArrayList` / `LinkedHashMap`。

---

## 4. 词法分析设计（✅ 已实现）

### 4.1 职责与接口

**输入**：整个源文件字符串（`Compiler.readSource` 按行读入并补 `\n`）。
**输出**：`List<Token>`，按源码顺序排列，每个 token 带行号。
**错误**：只报 a（非法符号）。

```java
public List<Token> tokenize();   // sysy/lexer/Lexer.java
```

词法器不抛异常；扫描到文件尾自然结束。

词法器还维护一个 `output` 缓冲（`getOutput()` 访问）：每产生一个 token，就追加一行 `类别码 原文`，中间一个空格。它只记录 token，不记录空白/注释/非法字符，也不含 `Parser.output` 里的 `<非终结符>` 行；正式输出仍以 `tokenize()` 返回的 `List<Token>` 为准。

### 4.2 扫描算法

单趟、最大匹配（maximal munch）：

```
while pos < length:
    c = source[pos]
    跳过空白/换行（换行 lineNum++）
    跳过 // 或 /* */ 注释（块注释内换行计数）
    字母/下划线 → readWord()（标识符或关键字）
    数字        → readNumber()（十进制整数）
    '"'         → readQuoted(STRCON)
    '\''        → readQuoted(CHARCON)
    其它        → readOperator()（先双字符，再单字符，再 &/| 特殊处理）
                仍不认识 → 报 a，pos++
```

不变量：

- 每次循环 `pos` 至少前进 1，扫描一定终止；
- `lineNum` 单调不减；
- token 的 `value` 保留原文（字符串/字符常量含引号），需要解码时由语义/中端负责。

### 4.3 标识符、关键字与常量

- 标识符：`[A-Za-z_][A-Za-z0-9_]*`；扫描完整单词后查 `KeywordTable`，命中为关键字，否则 `IDENFR`。
- 整型常量：连续的十进制数字；不处理后缀、十六进制、负号（负号是单独的一元运算符）。
- 字符常量：`'...'`，支持 `\n \t \r \0 \\ \'` 等转义；词法器只做“找结束引号”，不解码值。
- 字符串常量：`"..."`，支持转义；值保留引号内原文（含引号）。
- 未闭合的字符串/字符常量：报 a，返回 `null`，不产生 token（防御性处理，非评测用例）。

### 4.4 注释

- `//`：跳到行尾（不含换行），换行由主循环计数。
- `/* ... */`：跳到最近的 `*/`；期间每遇到 `\n` 递增 `lineNum`。
- 未闭合块注释：报 a（异常输入，评测不覆盖）。

### 4.5 运算符与界符

`readOperator()` 的匹配顺序：

1. 双字符表 `TWO_CHAR`：`<= >= == != && ||`（保证 `<=` 不会被拆成 `<` 和 `=`）；
2. `SINGLE_OF_PAIR`：单独的 `&` / 竖线 —— **报 a，但仍生成 `AND` / `OR` 记号**。这是文法说明明确要求的：a 类错误不应让后续语法分析崩掉，单词本身仍按 `&` / `|` 记录；
3. 单字符表 `ONE_CHAR`：`+ - * / % < > = ! ; , ( ) [ ] { } :`。

### 4.6 错误处理

| 情况 | 行为 |
|---|---|
| 单独的 `&` / 竖线 | 报 a；生成 `AND` / `OR` token，`value` 保留单个字符 |
| 未闭合字符串/字符 | 报 a；不产生 token |
| 未闭合块注释 | 报 a；跳过到文件尾 |
| 其它非法字符 | 报 a；跳过该字符 |

a 类错误的行号是符号所在行（`lineNum` 当前值）。

### 4.7 扩展点

- 新关键字：只改 `KeywordTable`；
- 新运算符/界符：只改 `OperatorTable` 和 `TokenType`；
- 新扫描形态（十六进制、浮点、宽字符）：改 `Lexer`，并同步词法测试。

### 4.8 测试

- 对 `tools/samples/*.sy` 做词法扫描，确认 token 数、首尾 token、行号；
- 对 `&` / `|` 变异，确认报 a 且后续仍能解析；
- 注释跨行后，后续 token 行号正确。

---

## 5. 语法分析设计（✅ 已实现）

### 5.1 策略：递归下降

每个非终结符对应一个 `parseXxx()` 方法，方法上方注明产生式。选择递归下降而不是 LR/生成器，原因：

- SysY 文法规模小，手写代码可读；
- 错误恢复可以逐产生式精细控制（这是本实验最重要的得分点）；
- 不需要额外工具链，符合 Java 8 + 无第三方库的约束。

左递归产生式（`MulExp → MulExp ...`、`AddExp → AddExp ...`、`RelExp/EqExp/LAndExp/LOrExp`）用**循环**消除：

```java
ASTNode node = new ASTNode(AstType.ADD_EXP);
node.addChild(parseMulExp());
while (check(PLUS) || check(MINU)) {
    Token op = next();              // 记录运算符（中端准备，见 6.11）
    node.addChild(parseMulExp());
}
```

EBNF 的 `[...]` / `{...}` 分别用 `if` / `while` 展开。运算符优先级由方法调用链保证：

```
Exp → AddExp → MulExp → UnaryExp → PrimaryExp
Cond → LOrExp → LAndExp → EqExp → RelExp → AddExp
```

### 5.2 AST 表示

`ASTNode` 是**通用节点**，不是“每个非终结符一个 Java 类”：

```java
public class ASTNode {
    public String nodeType;      // AstType 常量
    public String kind;          // 语句/初值/case 的形态
    public String declType;      // int / char / void
    public String name;          // 标识符
    public Token token;          // 定位/字面量
    public String formatStr;     // printf 格式串
    public int endLine = -1;     // Block 的 '}' 行号
    public boolean isConst, isStatic, isArray;
    public List<ASTNode> children;
}
```

取舍：

- **优点**：新增文法节点不用加类、不用改访问者接口；解释器式的 `switch (nodeType)` 在语义/中端集中。
- **缺点**：字段含义随 `nodeType` 变化，编译期类型安全弱；靠 `AstType` 常量和注释约束。
- 对课程规模，这个取舍是合适的；如果未来文法膨胀，再考虑按节点类型拆类。

`AstType` 集中定义：

- 节点类型常量（`COMP_UNIT`、`DECL`、`IF` 等）；
- 形态常量：`StmtKind`（assign/if/while/switch/break/continue/return/printf）、`CaseKind`（case/default）、`InitKind`（brace/string）。

**字段使用约定**（只列常用）：

| 节点 | 关键字段 / children 顺序 |
|---|---|
| `CompUnit` | children：Decl / FuncDef / MainFuncDef，按源码顺序 |
| `ConstDecl` / `VarDecl` | children：BType，然后若干 ConstDef / VarDef；`isStatic` 在 VarDecl |
| `ConstDef` / `VarDef` | `name`、`token`、`isArray`；children：可选 ConstExp（数组长度），可选 InitVal / ConstInitVal |
| `FuncDef` | `name`、`token`（函数名）、`declType`（返回类型）；children：FuncType，可选 FuncFParams，Block |
| `MainFuncDef` | `token`（`int`）；children：Block |
| `FuncFParam` | `name`、`token`、`declType`、`isArray`；children：BType |
| `Block` | `token`（`{`）、`endLine`（`}` 行）；children：BlockItem |
| `Stmt` | `kind` 区分形态；赋值：children LVal, Exp；if：Cond, Stmt, [Stmt]；while：Cond, Stmt；switch：Exp, CaseStmt...；return：可选 Exp；printf：`formatStr` + 若干 Exp |
| `CaseStmt` | `kind`（case/default）、`token`；case 的 children 第一个是 Number，其余是 Stmt |
| `LVal` | `name`、`token`；可选 children：下标 Exp |
| `UnaryExp` | 函数调用：`name`、`token`、可选 FuncRParams；否则 children 为 UnaryOp/BType/PrimaryExp |
| `Number` | `token`（INTCON 或 CHARCON） |
| 二元表达式 | children 为操作数；**运算符记录见 6.11** |

### 5.3 语法分析与错误码

文法说明只为部分产生式列出了错误码；解析器的原则是：**能确定属于哪个产生式的缺失，就报该产生式对应的码；不能确定时，报一个不会造成连锁的“兜底码”**。

| 产生式 | 错误码 | 说明 |
|---|---|---|
| ConstDecl / VarDecl | i | 缺 `;` |
| ConstDef / VarDef | k | 缺 `]`；缺 Ident / `=` 时也用 k 兜底 |
| FuncDef / MainFuncDef / FuncType | j | 缺 `)` 或函数头部结构错误 |
| FuncFParam | k | 缺 `]`；缺 Ident 时兜底 k |
| Stmt（if/while/switch/printf） | j | 缺 `)` / `{` |
| Stmt（break/continue/return/赋值/表达式） | i | 缺 `;` |
| LVal | c / k | 缺 Ident 兜底 c；缺 `]` 报 k |
| PrimaryExp / UnaryExp | j | 缺 `)` / 非法基本表达式 |
| 逻辑与/或 | a | 由词法阶段的单 `&` 或单竖线触发 |

**实现位置**：`Parser.expect(type, code)`。失败时：

```java
private Token expect(String type, ErrorCode code) {
    if (check(type)) return next();
    diagnostics.addParser(prevLine(), code);   // 行号 = 前一个记号
    return null;                               // 不消费
}
```

`addError(code)` 用于“当前记号无法开启任何合法结构”的情况，行号取 `curLine()`。

### 5.4 错误恢复（本实验的关键设计）

目标：**一次错误只产生一条诊断，且不把后续行带偏**。具体手段：

#### 5.4.1 `expect` 失败不消费

如果 `expect(SEMICN)` 失败，当前记号可能是下一行的 `}`、下一语句的首 token 等；消费它会破坏后续解析。因此 `expect` 只报错、返回 `null`，由调用方决定是否继续。

#### 5.4.2 可选成分先判断首 token

可选 `Exp`、`FuncFParams`、`FuncRParams` 不能“看到不是结束符就当有”：

```java
// 正确：只有下一个 token 能开启表达式才解析
if (!check(SEMICN) && canStartExp()) {
    node.addChild(parseExp());
}
expect(SEMICN, ErrorCode.MISSING_SEMICN);

// 错误做法（会产生连锁）：
// node.addChild(parseExp());  // 会把 '}' 当表达式吃掉
```

`canStartExp()` 接受：`+ - ! ( IDENFR INTCON CHARCON`。这覆盖了 SysY 表达式的所有首 token。

同理，函数形参表只在 `check(INTTK) || check(CHARTK)` 时解析；否则把当前 token 留给 `expect(RPARENT)` 报 j。

#### 5.4.3 语句级试探与回滚

`Stmt` 以 Ident 开头时可能是：

- 赋值 `LVal '=' Exp ';'`
- 表达式语句 `Exp ';'`（函数调用、数组元素等）

解析器先按赋值试：

```java
int savedPos = pos;
int savedOut = output.size();
int savedErr = diagnostics.parserMark();

ASTNode lval = parseLVal();
if (check(ASSIGN)) {
    // 确认是赋值
} else {
    pos = savedPos;
    // 回滚 output
    diagnostics.parserRollbackTo(savedErr);
    // 按表达式语句重新解析
}
```

回滚必须同时撤销：记号位置、打印输出、试探期间报的解析错误。任何一项漏掉都会造成“幽灵错误”或输出错位。

#### 5.4.4 进度保护

`CompUnit`、`Block`、`CaseStmt` 的循环中保存 `oldPos`；如果一轮解析没有前进，报一个兜底错误并 `next()` 消费一个 token，防止死循环。

#### 5.4.5 不追求“修复语法树”

文法说明保证“不会出现导致语法树不能正确建立的错误”。因此解析器不需要做复杂的插入/删除修复；目标是**报对一条错误并继续到下一行/下一项**，而不是构造一棵完美的树。语义分析在有语法错误时也不会被信任（同行的语义错误被抑制）。

### 5.5 `i/j/k` 行号规则

- 缺 `;`：报分号前一个终结符所在行；
- 缺 `)`：报 `)` 前一个终结符所在行；
- 缺 `]`：报 `]` 前一个终结符所在行。

实现上统一用 `prevLine()`（当前 `pos-1` 的行），因为 `expect` 不消费当前 token，`pos-1` 正是“本应出现缺失符号的位置之前”的最后一个已消费 token。

### 5.6 AST 不变量

- children 非空（除个别占位节点）；顺序与产生式右部一致；
- `Block.endLine` 在 `}` 成功消费时设置为 `}` 的行号；缺失时为 `prevLine()`；
- 标识符名字只在声明处、LVal、函数调用处写入 `name`；其余节点为 `null`；
- 字面量节点的 `token` 必须非空，供语义/中端取值；
- 语法错误不会阻止 AST 构建；错误节点可能缺少字段，语义/中端只在“无错误”时使用 AST。

### 5.7 复杂度

- 正常路径：每个 token 被消费一次，O(n)；
- 试探路径：赋值试探最多回退一次，且只回退到语句开头，整体仍为 O(n)；
- 不存在跨文件的全局回溯。

### 5.8 测试与扩展

**现有回归**：`tools/mutation_sweep.py` 对样例逐个删除 `;` / `)` / `]` / `&|` 的一半，断言“恰好一条错误、行号与错误码正确”。这是改动词法/语法后必须跑的测试。

**新增一条文法的步骤**：

1. `TokenType` 加终结符；关键字/运算符表登记；
2. `AstType` 加节点/形态常量；
3. `Parser` 仿照相邻产生式写 `parseXxx()`，挂到父产生式；可选成分用 `canStartExp()` 等守卫；
4. 如有语义检查，在 `SemanticAnalyzer` 加分支；
5. 如涉及新错误码，在 `ErrorCode` 加枚举；
6. 跑 `mutation_sweep.py`，并加一个覆盖新文法的正确样例。

### 5.9 已知取舍

- `Parser.output` 是早期“语法分析实验”的打印缓冲：每消费一个 token 记录 `类别码 原文`，每归约一个产生式记录 `<非终结符>`（例如 `<AddExp>`）；当前不写文件，仅供调试。它不是 AST 的一部分。
- 某些缺失（例如 ConstDef 缺 Ident）不在官方错误表中，解析器用 k 兜底；测试程序只覆盖官方列出的错误，因此不会影响评分。
- 删除一个 `;` 若下一行行首正好是 `;`，或删除的是整行空语句，程序仍然合法，任何编译器都无法判定；`mutation_sweep.py` 会跳过这两类。

---

## 6. 语义分析设计（✅ 已实现）

### 6.1 职责

语义分析做两件事：

1. **建立符号表**：登记全局/局部变量、常量、函数、形参，分配作用域编号，供 `symbol.txt` 输出；
2. **语义检查**：名字解析、类型推导、常量表达式检查，产生 b–h、l–n 类错误。

它**不**做：

- 代码生成、常量折叠成机器值（目前只判类型，不求值；求值是中端准备的一部分）；
- 控制流分析（g 类错误按文法说明只看函数末尾）；
- 优化。

### 6.2 遍历顺序与作用域

`analyze(CompUnit)` 按源码顺序遍历顶层：

- 遇到 `Decl`：先处理其中的 `ConstDecl` / `VarDecl`（`global=true`）；
- 遇到 `FuncDef`：`analyzeFuncDef`；
- 遇到 `MainFuncDef`：`analyzeMainFuncDef`。

这个顺序保证“全局声明从声明处开始可见”：后面的函数能看到前面的全局符号，前面的函数看不到后面的声明。

`analyzeDef` 的顺序尤其重要：

1. 检查同作用域重定义（b）；
2. 递归分析数组长度 `ConstExp` 内部的名字使用（c）和类型（e）；
3. 检查初值类型（e）与常量性；
4. **最后**才把符号插入符号表。

这样 `int a = a;` 中的右值 `a` 解析到外层同名变量，而不是刚声明的自己，符合“先定义再使用”。

`analyzeFuncDef`：

- 先插入函数符号（保证递归调用可见），再进入函数作用域；
- 形参与函数体顶层声明共享该作用域（`analyzeBlock(block, false)`）；
- 函数体结束后检查 g；
- 退出作用域。

`analyzeMainFuncDef`：

- 进入一个新作用域；
- `curFuncRet = int`；
- 检查 g；
- 不把 `main` 插入全局符号表（当前语义检查不需要；中端会特殊处理 `MainFuncDef`）。

### 6.3 类型系统

SysY 的 5 种取值类型：

| 类型 | 用途 | 运算/规则 |
|---|---|---|
| `int` | 32 位有符号 | 算术、关系、相等、条件；结果仍为 `int`（关系/逻辑结果为 `int` 0/1） |
| `char` | 8 位无符号 | 算术按模 256 回绕；比较按无符号；结果仍为 `char`（逻辑结果为 `int`） |
| `int[]` | 一维 int 数组 / 数组参数 | 可下标（下标必须 `int`）；可整体传给数组参数；不能整体赋值 |
| `char[]` | 一维 char 数组 / 数组参数 | 同上；`printf("%s", ...)` 要求 `char[]` |
| `void` | 仅函数返回类型 | 不能作为值参与运算/赋值/传参 |

**类型匹配规则**（e 类错误的核心）：

- 不做隐式转换；`int` 与 `char` 混合运算、赋值、传参、返回都报 e；
- 显式转换 `(int) expr` / `(char) expr` 改变表达式类型；操作数必须是基本类型；
- 数组下标必须是 `int`；
- 非数组不能下标；
- 数组必须下标到元素才能作为赋值目标；
- 函数调用实参类型必须与形参完全一致（数组对数组、元素对元素）；
- `switch` 的 `case` 常量类型必须与 switch 表达式类型一致，且二者必须是 `int`/`char`；
- 条件表达式必须是 `int`/`char`（数组/void 报 e）。

**char 的语义细节**（中端/优化必须遵守）：

- 无符号 8 位，值域 0–255；
- 算术溢出按模 256 回绕；
- `char` 与 `char` 运算结果仍是 `char`；
- 逻辑运算 `! && ||` 的结果始终是 `int`（0/1）；
- 关系/相等表达式的结果按文法说明只在 `Cond` 中出现；当前语义分析把 `RelExp/EqExp` 的结果类型取操作数类型，这是**有意的简化**（见 6.10）。

### 6.4 常量表达式与常量求值

文法中的 `ConstExp` 用于：

1. 数组长度（必须是 `int` 型常量表达式）；
2. 常量初值；
3. 全局变量初值。

当前实现 `constExpType(ASTNode)` 做两件事：

- 判断表达式是否是**编译期常量表达式**：只允许数字、字符常量、常量标识符、常量数组元素、显式转换、`+ - !`、`* / % + -`；
- 返回其类型（`int` / `char`）或 `null`（不是常量表达式）。

它**不求值**，只判类型。`SemanticAnalyzer` 用它：

- 数组长度：要求 `INT`，否则 e；
- 常量初值 / 全局变量初值：要求每个初值元素都是常量表达式，否则 e；
- 局部变量初值：不要求常量。

**中端准备**：需要新增 `ConstEvaluator`，在类型之外返回值：

```
ConstValue { String type; long value; }
```

要求：

- 支持 `int` / `char`、显式转换、一元 `+ - !`、二元算术；
- 遇到变量、函数调用、裸数组、非常量下标返回 `null`；
- 除零、溢出等异常情况返回 `null`（不在这里报错，语义阶段已保证合法）；
- `char` 值按 0–255 归一化；
- 结果用于：数组长度、常量初值、全局变量初值、`switch` case 值、IR 常量折叠。

实现上可以复用/重构 `constExpType` 的遍历逻辑，但**不要改变现有语义诊断行为**；先加 value 版本，再让 type 版本委托给它，最后用回归测试确认错误输出不变。

`SemanticAnalyzer` 顶部的 `CHECK_ARRAY_LEN`（数组长度必须是 int 常量表达式）和 `CHECK_CONST_INIT`（常量/全局初值必须是常量表达式）是实验开关，正式提交保持 `true`。

### 6.5 名字与符号检查（b / c）

**b 类：名字重定义**

- 同一作用域内变量/常量/函数不能重名，即使类型不同；
- 形参不能与同作用域其它名字重名；
- 函数名与全局变量不能重名；
- 函数重定义时，**仍要完整分析函数体内部**（文法说明特别要求），不能因为重定义就跳过；
- 报错行号：标识符所在行。

**c 类：未定义名字**

- `LVal` 使用的名字必须已声明；
- 函数调用名必须已声明，或是运行时库函数；
- 运行时库函数名不需要用户声明，也不能被用户变量/函数占用（文法说明保证测试不这样做）；
- 报错行号：标识符所在行。

**库函数名误用**：

- 把库函数名当变量用（`int a = get_int;`）→ e（不是 c）；
- 把变量名当函数调用（`int x; x();`）→ e；
- 把用户函数名当变量用 → e。

### 6.6 函数调用检查（c / d / e）

`analyzeCall` 的顺序：

1. 递归分析所有实参表达式（即使函数未定义，也要发现实参内部的错误）；
2. 查符号表；
3. 未找到：
   - 是运行时库函数 → 按预定义签名检查个数（d）和类型（e），返回库函数返回类型；
   - 否则 → c；
4. 找到但不是函数 → e；
5. 是函数 → 比较实参个数（d）；逐个比较类型（e）；返回函数返回类型。

**运行时库签名**：

| 函数 | 返回 | 参数 |
|---|---|---|
| `get_int` | `int` | 无 |
| `get_char` | `char` | 无 |
| `get_string` | `void` | `char[]`, `int` |
| `put_int` | `void` | `int` |
| `put_char` | `void` | `char` |
| `put_string` | `void` | `char[]` |

库函数不进入 `symbol.txt`（它们不是用户声明的符号）。

### 6.7 语句检查

| 语句 | 检查 |
|---|---|
| 赋值 `LVal = Exp;` | 左值可写（非 const、非数组整体）、左右类型完全一致（e）；数组元素的下标必须 int |
| 表达式语句 | 递归检查表达式；允许空语句 `;` |
| 语句块 | 进入新作用域；逐项分析声明/语句 |
| `if (Cond) Stmt [else Stmt]` | Cond 必须是 int/char；递归分析分支 |
| `while (Cond) Stmt` | Cond 必须是 int/char；loopDepth++ 后分析 body |
| `switch (Exp) { CaseStmt }` | Exp 必须是 int/char；case 值类型匹配、不重复；最多一个 default；switchDepth++ 后分析各 case 内语句 |
| `break;` | 必须在 while 或 switch 内（m） |
| `continue;` | 必须在 while 内（m；switch 不算） |
| `return [Exp];` | 有返回值函数：空 return / 表达式类型不匹配 → e；void 函数带值 return → f |
| `printf(StringConst {, Exp});` | 格式符个数 = 表达式个数（l）；每个格式符与对应表达式类型匹配（e） |

**switch 的细节**：

- case 值从 `Number` token 取：字符常量按 ASCII 解码，整型常量按十进制解析；
- 重复 case 值（按数值比较，`'a'` 与 `97` 是否算重复？当前实现按数值比较，类型不同还会额外报 e；测试应避免这种歧义）；
- 多个 default → n；
- case 内的语句仍要递归分析（包括 break/continue 的上下文）；
- switch 的 fall-through 语义在 IR 生成时保留（见 7.6）。

### 6.8 函数返回检查（f / g）

**f 类**：

- void 函数出现 `return expr;` → f，行号 return。

**e 类**：

- 非 void 函数出现 `return;` → e（返回类型不一致），行号 return；
- 非 void 函数的 `return expr;` 表达式类型与返回类型不一致 → e。

**g 类**：

- 非 void 函数（含 main）的函数体**最后一条语句**不是 `return` → g，行号函数体结尾 `}`；
- “最后一条语句”的判定：`Block` 的最后一个 `BlockItem` 的第一条（也是唯一一条）`Stmt`；只认 `StmtKind.RETURN`；
- 不做控制流分析：`if/else` 各分支都 return 也仍然报 g。这是按文法说明“只需要考虑函数末尾是否存在 return 语句，无需考虑控制流”的有意取舍；
- 文法说明还保证“有返回值的函数 Block 的最后一句一定会显式给出 return”，所以这样判不会误报真实用例；
- `G_LOOK_INSIDE` 开关可临时打开“宽松读法”（检查 if/else/嵌套块），仅用于探测平台参考实现，正式提交保持 `false`。

### 6.9 `printf` 检查（l / e）

格式串按引号内文本扫描：

- `%d` → 对应表达式必须是 `int`；
- `%c` → 必须是 `char`；
- `%s` → 必须是 `char[]`；
- 格式符个数与表达式个数不等 → l（行号 printf）；
- 单个格式符类型不匹配 → e（行号 printf）；
- 格式串本身缺失/不合法（异常输入）→ 防御性报 l，并继续分析实参内部。

注意：文法中字符串的普通字符不包含 `%`，所以不需要处理 `%%`；当前实现把 `%` 后的任意字符都当作一个格式符。

### 6.10 已知取舍

1. **关系/相等表达式的类型**：文法规定 `Exp → AddExp`，关系/逻辑运算只能出现在 `Cond` 中，不会参与赋值/传参的类型检查。因此 `RelExp/EqExp` 的结果类型取操作数类型即可；真正的 0/1 结果由 IR 生成保证。
2. **g 只看最后一条语句**：见 6.8；这是文法说明的明确要求。
3. **不检查未初始化变量**：SysY 不要求 definite assignment；局部变量未初始化时运行值未定义。
4. **不检查数组越界**：语言没有运行时边界检查；IR 不插入边界检查，优化也不能假设越界不会发生（见 8.4）。
5. **全局变量初值必须是常量表达式**：已检查；局部变量初值可以用已声明变量。
6. **常量数组的部分初始化**：语义只检查元素类型与常量性；补零由 IR 生成负责。
7. **同名 case 值的类型**：`'a'` 与 `97` 数值相同但类型不同；当前先按数值判重复，再按类型报 e。测试应避免这种写法。
8. **static 局部初值**：文法说明保证其初值在编译期可求值；当前语义检查没有为“非常量 static 初值”单独设错误码（测试不出现反例）。IR 生成按常量表达式求值，求值失败按内部错误处理。

### 6.11 为中端预留的信息（✅ 已实现）

当前语义分析已经完成了“检查”，但 AST 还没有保存中端需要的全部信息。**开始中间代码生成之前，必须先补齐下面几项**（6.11.5 为可选项）。这些改动不应改变任何现有诊断输出。

#### 6.11.1 二元表达式的运算符

当前 `parseMulExp/addExp/relExp/eqExp` 只把运算符 `next()` 掉，没有保存。AST 只知道“这是一个 MulExp”，不知道是 `*` 还是 `/`。中端无法生成正确的 IR。

**设计**：在 `ASTNode` 增加

```java
public List<Token> opTokens = new ArrayList<>();
```

语义：对于 `a + b - c` 这样的 n 元节点，`children = [a, b, c]`，`opTokens = [+, -]`，长度 = `children.size() - 1`。Parser 在每次循环中把 `next()` 返回的运算符 token 加入 `opTokens`。对 `LAndExp/LOrExp` 也建议记录（虽然节点类型已经区分 `&&`/`||`，但统一处理更简单）。

影响范围：`Parser.parseMulExp/parseAddExp/parseRelExp/parseEqExp`（以及可选的 `parseLAndExp/parseLOrExp`）；`SemanticAnalyzer` 不读该字段，现有行为不变。

#### 6.11.2 名字解析结果

当前 `SymbolTable` 在 `exitScope()` 时弹出作用域 Map，只保留 `allSymbols`；AST 的 `LVal`/函数调用只保存名字。中端若重新查表，需要重建作用域，容易与语义阶段的结果不一致。

**设计**：在 `ASTNode` 增加

```java
public Symbol symbol;   // LVal / 函数调用 / 声明节点解析到的符号
```

在语义分析时填充：

- `checkLVal` 找到符号后写入 `lval.symbol`；
- `analyzeCall` 找到用户函数后写入调用节点的 `symbol`；
- 声明节点（ConstDef/VarDef/FuncDef/FuncFParam）写入刚插入的 `Symbol`；
- 库函数调用不写 `Symbol`（或写一个预定义的库函数 Symbol，需与用户符号区分）。

这样中端通过 `node.symbol` 直接拿到类型、作用域、是否 const/static/数组/函数，不需要再查表。

#### 6.11.3 常量值与数组长度

在 `Symbol` 增加：

```java
public Object constValue;      // 标量常量的值（Integer/Long，char 为 0..255）
public int arrayLength = -1;   // 数组长度（元素个数）
public boolean isGlobal;       // 是否全局作用域声明
```

由语义分析在 `analyzeDef` 中填充：

- 标量常量：`constValue = ConstEvaluator.eval(init)`；
- 数组：`arrayLength = ConstEvaluator.eval(数组长度 ConstExp)`；
- 全局/局部：`isGlobal = global`（注意 local static 仍然是局部作用域，但存储是全局的；`isStatic` 已存在）。

常量数组的元素值可以按需由中端从声明 AST + `ConstEvaluator` 重新求值；如果性能/实现方便，也可以缓存在 `Symbol` 里（例如 `List<Long> constElements`）。

#### 6.11.4 函数符号与调用签名

- `FuncDef` 的 `Symbol` 已经保存 `returnType` / `paramTypes`；中端需要从 `ASTNode.symbol` 拿到它；
- `MainFuncDef` 没有插入符号表；中端按节点类型特殊处理即可；
- 调用节点的 `symbol` 指向用户函数；库函数调用按名字匹配预定义签名；
- 形参节点的 `symbol` 指向形参 Symbol；中端据此建立“参数 → 局部槽”的映射。

#### 6.11.5 类型标注（可选）

中端可以重新推导表达式类型，但为了避免重复逻辑，可以在 `ASTNode` 增加 `valueType`，由语义分析在 `analyzeExp` 返回时写回。**建议先不做**：类型推导逻辑集中在语义分析，中端信任语义结果并按 AST 结构生成；如果遇到类型歧义再补。

#### 6.11.6 回归要求

补齐上述字段后：

- 重新跑 `tools/mutation_sweep.py`；
- 对全部语义测试用例比较 `error.txt` / `symbol.txt`，必须逐字节一致；
- 新增一个“中端标注”单元测试：对典型程序检查 `LVal.symbol`、`ConstDef.symbol.constValue`、`opTokens` 是否符合预期。

---

## 7. 中间代码生成设计（✅ 已实现）

### 7.1 设计决策：自定义三地址 IR + LLVM emitter

有三种可选路线：

| 方案 | 做法 | 优点 | 缺点 |
|---|---|---|---|
| A | AST 直接拼接 LLVM IR 文本 | 最快出结果 | 无法做与目标无关的优化；文本操作易错；难以测试 |
| B | 以 LLVM IR 作为唯一中间表示，优化 LLVM IR 文本/内存模型 | 与目标一致 | 需要解析/表示 LLVM IR；优化受 LLVM 语法约束；课程中端内容不清晰 |
| C | 自定义类型化三地址 IR（CFG + SSA 临时值），优化后再 emit LLVM | 目标无关、易测试、优化空间大、职责清晰 | 多一层 lowering；需要自己维护 IR 不变量 |

**选择 C 的变体（✅ 已实现）。** 理由：

- 课程要求“中间代码生成”和“代码优化”作为独立阶段；自定义 IR 能把二者与 LLVM 文本细节解耦。
- Java 8 无 LLVM 库，直接操作 LLVM 文本做优化不现实。
- IR 可以独立做单元测试和 `IrVerifier`，出错时定位比在文本里找问题容易。
- 如果后续课程要求 MIPS 或其它目标，只需换 emitter，IR 和优化不变。

**实现上的简化**：IR 保留类型、基本块、临时值和 GEP，但采用**内存模型**（局部变量/形参
一律 `alloca` + `load/store`），不强制 SSA、不使用 `phi`。表达式结果仍是新的临时值，
基本块有显式 CFG；短路 `&&`/`||` 通过基本块 + 结果槽实现。这样后端实现简单、正确性容易
保证，`mem2reg`/寄存器分配留给后续优化 pass。IR 的文本形式直接按 LLVM IR 输出（第 9 章），
MIPS 后端消费同一份内存 IR（9.10）。

### 7.2 IR 总体模型

```
IrModule
├── List<GlobalVar> globals          全局变量/常量数组/字符串常量
├── List<IrFunction> functions
└── StringPool strings               字符串字面量池（去重）

IrFunction
├── String name
├── IrType returnType
├── List<Param> params
├── List<BasicBlock> blocks
└── BasicBlock entry

BasicBlock
├── String label
├── List<IrInst> insts
└── Terminator terminator           br / condbr / ret / unreachable
```

**类型**：

```
IrType := I32 | I8 | Ptr(elemType) | Array(n, elemType) | Void | Func(ret, params)
```

- `I32`：`int`；
- `I8`：`char`；
- `Ptr(T)`：指向 T 的地址（数组参数、数组元素地址、字符串）；
- `Array(n, T)`：长度为 n 的数组对象（全局数组/local alloca 的类型）；
- `Void`：仅函数返回；
- `Func`：函数签名（用于 `FuncRef` 与调用检查）。

内部保留 `Ptr(T)` 的元素类型，便于 GEP/load/store 做类型检查；emit LLVM 时映射为**类型化指针**
（`T*`，见 9.3），与课程 `LLVM题目说明.txt` 的运行时库声明一致。

**值**：

| 值 | 说明 |
|---|---|
| `ConstInt(value, type)` | 整数/字符常量；`type` 为 I32 或 I8 |
| `ConstStr(label)` | 字符串常量（指向 `[N x i8]` 的地址） |
| `GlobalRef(globalVar)` | 全局变量/数组的地址 |
| `FuncRef(function)` | 函数引用 |
| `Temp(id, type)` | 临时值（SSA：单次定义） |
| `Param(index, type)` | 函数形参 |
| `Undef(type)` | 未定义值（仅用于占位，尽量不用） |

**指令集**（最小集合）：

| 类别 | 指令 | 说明 |
|---|---|---|
| 算术 | `add / sub / mul / sdiv / srem / udiv / urem` | `int` 用 `sdiv/srem`；`char` 用 `udiv/urem`；结果类型同操作数 |
| 比较 | `icmp(pred, lhs, rhs)` | pred：`eq/ne/slt/sle/sgt/sge/ult/ule/ugt/uge`；结果 **I32 0/1** |
| 转换 | `zext / trunc` | `char → int` 用 zext；`int → char` 用 trunc |
| 内存 | `alloca / load / store / gep` | `alloca` 只在 entry 块；`gep` 计算数组元素地址 |
| 控制 | `br / condbr / ret / unreachable` | 每个基本块必须以终结指令结束 |
| 调用 | `call(func, args, retType)` | 用户函数/运行时库 |
| 数据 | `phi / copy` | 预留（v1.1 内存模型未使用；短路值形式用结果槽，见 7.5.3） |
| 常量 | `constInt / constStr / globalRef / funcRef` | 作为指令操作数 |

**SSA 纪律**：

- `Temp` 单次定义；表达式结果都用新 temp；
- 可变变量用 `alloca` 槽 + `load/store`（内存模型），不强行做 SSA；
- 控制流汇合处需要值合并时可用 `phi`（例如 `&&`/`||` 的值形式）；v1.1 实现改用结果槽，
  不依赖 `phi`；
- 后续可选 `mem2reg` 把非取址的标量槽提升为 SSA（见 8.5）。

**基本块不变量**：每个块恰好一个终结指令，且必须是最后一条；`phi` 只能是块首连续的若干条；`br/condbr` 的目标必须存在。

### 7.3 IR 构建接口

```java
public final class IrBuilder {
    public IrBuilder(ASTNode compUnit, SymbolTable symtab) { ... }
    public IrModule build() { ... }

    // 内部辅助
    private Value genExpr(ASTNode exp);
    private void genCond(ASTNode cond, BasicBlock trueBB, BasicBlock falseBB);
    private Address genAddr(ASTNode lval);
    private void genStmt(ASTNode stmt);
    private void genBlock(ASTNode block);
    private void genFuncDef(ASTNode func);
    private void genGlobalDecl(ASTNode def);
}
```

设计要点：

- `genExpr` 返回 `Value`（带类型）；`void` 调用返回特殊 `VoidValue`，只允许出现在表达式语句中；
- `genCond` 不物化 0/1，而是直接生成到 `trueBB/falseBB` 的分支，天然支持短路；
- `genAddr` 返回元素地址（`Ptr(T)`），用于赋值目标和数组元素读取；
- 所有 `alloca` 在函数 entry 块统一创建（先扫描局部声明），避免在循环体中动态增长栈；
- 每个函数维护临时值/标签计数器，编号确定。

### 7.4 变量与地址模型

**变量分类**：

| 变量 | IR 表示 |
|---|---|
| 全局标量 | `GlobalVar`，类型 I32/I8；`load/store` 通过 `GlobalRef` |
| 全局数组 | `GlobalVar`，类型 `Array(n, T)`；元素地址用 `gep` |
| 局部标量 | `alloca T`（entry 块）；`load/store` |
| 局部数组 | `alloca Array(n, T)`；元素地址用 `gep` |
| 形参（标量） | entry 块 `alloca`，把 `Param` 存入；后续按局部变量处理 |
| 形参（数组） | entry 块 `alloca Ptr(T)`，把 `Param` 存入；或直接用 `Param`（但为统一，存槽） |
| `static` 局部 | 模块级 `GlobalVar`，名字带函数/作用域后缀；跨调用保持状态 |
| 常量标量 | 不分配存储，使用处直接 `ConstInt`（除非需要地址；SysY 无取地址运算符） |
| 常量数组 | 分配全局/局部存储并初始化；元素读取用 load；写入在语义阶段已报 h |

**名字与唯一化**：

- 全局：`@name`（源码标识符只含字母/数字/下划线，LLVM 安全）；
- 函数：`@name`；
- 局部：`%name.scopeId`（同一源码名在不同作用域有不同 `scopeId`，避免冲突）；
- 形参槽：同局部命名；
- 静态局部：`@.static.<function>.<name>.<scopeId>`（用源码标识符不允许的 `.` 作分隔，避免与用户全局名冲突）；
- 临时值：`%t0`, `%t1`, ...（每函数独立计数）；
- 标签：`L0`, `L1`, ...（每函数独立计数）；
- 字符串：`@.str0`, `@.str1`, ...（模块级，去重）。

**`genAddr(LVal)`**：

- 标量变量：返回 `GlobalRef` 或 `alloca` 的地址（`Ptr(T)`）；
- 数组元素 `a[i]`：
  - 若 `a` 是全局/局部数组：`gep` 基址 + 0 + `i`；
  - 若 `a` 是数组形参：`gep` 指针 + `i`；
  - 先求下标表达式（必须 int），再计算地址；
- `LVal` 无下标且是数组：返回数组首元素地址（数组到指针的 decay），用于传参/`printf %s`；
- `LVal` 无下标且是标量：返回变量地址；
- 数组整体作为赋值目标在语义阶段已报 e，IR 不会遇到。

### 7.5 表达式 lowering

#### 7.5.1 基本规则

- 求值顺序：**从左到右**（二元运算先左后右；函数实参按源码顺序；赋值先算左值地址，再算右值）。C 标准未规定这些顺序，测试不应依赖；固定顺序保证可复现。
- 每个子表达式的结果放入新的 `Temp`（除非是常量/变量地址），便于优化。
- 类型检查信任语义阶段；IrBuilder 在 debug 模式下用断言检查类型匹配。

#### 7.5.2 各类表达式

| AST | 生成 |
|---|---|
| `Number`（INTCON） | `ConstInt(value, I32)`；值按 32 位截断 |
| `Number`（CHARCON） | 解码转义，`ConstInt(0..255, I8)` |
| `LVal` 标量 | `load` 地址 |
| `LVal` 数组元素 | `gep` + `load` |
| `LVal` 数组整体 | 首元素地址（`Ptr(T)`），用于传参 |
| `PrimaryExp` / `Exp` / `Cond` / `ConstExp` | 透明节点，递归子节点 |
| 一元 `+` | 直接返回操作数 |
| 一元 `-` | `sub 0, x`（char 用 I8，int 用 I32） |
| 一元 `!` | `icmp eq x, 0` → I32 0/1 |
| 显式 `(int) x` | 若 x 是 char：`zext I8→I32`；若已是 int：直接返回 |
| 显式 `(char) x` | 若 x 是 int：`trunc I32→I8`；若已是 char：直接返回 |
| `* / % + -` | 按 `opTokens` 逐个生成；int 用 sdiv/srem，char 用 udiv/urem；char 结果 I8 自动回绕 |
| 关系 `< > <= >=` | `icmp`，int 用有符号谓词，char 用无符号谓词；结果 I32 0/1 |
| 相等 `== !=` | `icmp eq/ne`；结果 I32 0/1 |
| 逻辑与 / 逻辑或 | 短路 CFG + `phi`，结果 I32 0/1（见 7.5.3） |
| 函数调用 | 先左到右求实参，再 `call`；数组实参传指针；char 实参按 ABI 处理 |
| 字符串常量 | 加入字符串池，返回 `ConstStr`（`Ptr(I8)`） |

> **类型注记**：语义阶段把 `RelExp/EqExp` 的结果类型记为操作数类型（因为它们只出现在条件上下文）；IR 中比较结果统一为 `I32` 的 0/1。`IrBuilder` 对这两类节点按自己的规则生成结果，不直接套用语义阶段的返回类型。

**char 的算术**：

- 用 I8 指令（`add i8`、`mul i8` 等）自然得到模 256 回绕；
- 除法/取余用 `udiv/urem`，因为 char 是无符号；
- 比较用无符号谓词（`ult/ule/ugt/uge`）；
- 逻辑结果用 I32，0/1。

**int 的算术**：

- 用 I32 指令；`sdiv/srem` 语义与 C/Java 一致（向零截断）；
- 除零、`INT_MIN / -1` 属未定义/异常情形，IR 直接生成指令，优化阶段不折叠（见 8.4）。

#### 7.5.3 短路求值

**值形式**（`&&`/`||` 的结果被赋值或参与运算时）：

```llvm
; e = a && b
  %a  = <gen a>
  %ab = icmp ne i32 %a, 0
  br i1 %ab, label %rhs, label %end
rhs:
  %b  = <gen b>
  %bb = icmp ne i32 %b, 0
  br label %end
end:
  %r  = phi i32 [ 0, %entry ], [ %bb, %rhs ]
```

```llvm
; e = a || b
  %a  = <gen a>
  %ab = icmp ne i32 %a, 0
  br i1 %ab, label %end, label %rhs
rhs:
  %b  = <gen b>
  %bb = icmp ne i32 %b, 0
  br label %end
end:
  %r  = phi i32 [ 1, %entry ], [ %bb, %rhs ]
```

（上面是 LLVM 形式示意。**v1.1 的实际实现不用 `phi`**：在 entry 块开一个 i32 结果槽，
两个分支分别 `store 0/1`，汇合块 `load`；详见 `IrBuilder.genLogicalValue`。这样 MIPS
后端只需要内存槽，不需要 phi 消解。条件上下文（`if`/`while`/`switch`）仍走短路 CFG，
见下面的 `genCond`。）

**条件形式**（`if`/`while` 的条件直接分支，不物化值）：

```
genCond(a && b, T, F):
    Lmid = newBlock()
    genCond(a, Lmid, F)
    Lmid: genCond(b, T, F)

genCond(a || b, T, F):
    Lmid = newBlock()
    genCond(a, T, Lmid)
    Lmid: genCond(b, T, F)

genCond(!a, T, F) = genCond(a, F, T)
genCond(other, T, F):
    v = genExpr(other)
    condbr v, T, F
```

这样 `if (0 && func())` 不会执行 `func()`，与文法说明的短路样例一致。

### 7.6 语句 lowering

#### 7.6.1 声明

- 局部标量：entry 块 `alloca T`；若有初值，`store`。
- 局部数组：
  - `alloca Array(n, T)`；
  - 有 `{...}` 初值：逐个元素求值/常量填充 `store`，不足补零；
  - 有字符串初值（仅 `char[]`）：按字节 `store`，不足补零；数组长度小于字符串长度时截断，不额外加 `\0`；
  - 无初值：不初始化（运行值未定义）；局部数组的部分初始化元素补零。
- 局部常量：
  - 标量：不分配，使用处直接常量；
  - 数组：按局部数组分配并初始化（允许下标/传参）。
- `static` 局部：生成模块级 `GlobalVar`，用常量初值初始化；无初值则 `zeroinitializer`；函数内所有引用走全局地址。
- 全局变量/常量：见 7.7。

#### 7.6.2 赋值与表达式语句

```
LVal = Exp;
```
1. `addr = genAddr(LVal)`；
2. `v = genExpr(Exp)`；
3. `store v, addr`。

表达式语句：`genExpr(exp)`；若结果是 `void` 调用，直接 `call`，不产生值。

#### 7.6.3 `if`

```
genCond(cond, thenBB, elseBB)
thenBB: <then stmt>; br endBB
elseBB: <else stmt>; br endBB
endBB:
```

无 else 时，`elseBB` 直接连到 `endBB`（或让 `genCond` 的 false 目标就是 `endBB`，少一个空块）。

#### 7.6.4 `while`

```
br condBB
condBB: genCond(cond, bodyBB, endBB)
bodyBB: <body>; br condBB
endBB:
```

- `continue` → `condBB`；
- `break` → `endBB`；
- 循环体中的变量是内存槽，天然支持多次迭代。

#### 7.6.5 `switch`

SysY 的 switch 是 C 风格**贯穿**：某个 case 匹配后，从该 case 的语句开始执行，直到 `break` 或 switch 结束；中间会依次执行后续 case 的语句（包括 default）。

生成策略：

1. 先求 selector 一次，得到 `%sel`；
2. 为每个 case/default 建一个基本块，**按源码顺序**排列；
3. dispatch 链：按源码顺序对每个 case 生成 `icmp eq %sel, const`，相等跳到对应 case 块，否则继续下一个比较；全部不匹配跳到 default 块（若有）或 end 块；
4. case/default 块内生成语句；块尾**不自动跳 end**，而是自然落到下一个 case 块（fall-through）；最后一个 case 块落到 end；
5. `break` → end；
6. `continue`（若 switch 在 while 内）→ 外层循环的 condBB；
7. `default` 可以在任意位置；dispatch 的无匹配目标指向 default 块；fall-through 顺序仍按源码。

示例（源码顺序 case 0, default, case 1）：

```
dispatch: cmp sel,0 -> case0 ; else -> default
case0:    stmts0; br default      ; 贯穿
default:  stmtsD; br case1        ; 贯穿
case1:    stmts1; br end
end:
```

注意：如果 `case0` 内有 `break`，则 `break` 直接跳 end，不再贯穿。

#### 7.6.6 `break` / `continue`

维护两个栈：

- `breakTargets`：while 的 end 或 switch 的 end；
- `continueTargets`：while 的 cond（switch 不压 continue 栈）。

`break` 取栈顶 `breakTargets`；`continue` 取栈顶 `continueTargets`。语义阶段已保证上下文合法（m 类错误），IR 只在合法程序上生成。

#### 7.6.7 `return`

- 有表达式：`v = genExpr(exp)`；`ret v`；
- 无表达式：`ret void`；
- 生成 `ret` 后当前块已终结；后续语句（不可达）可以生成到一个新的 dead 块并加 `unreachable`，或直接跳过；DCE 会清理 dead 块。设计选择：**跳过后续语句的生成**（但仍要正确维护块结构），减少无用 IR；如果跳过会破坏结构化标签，则生成 dead 块 + `unreachable`。
- 函数末尾若当前块未终结：void 函数补 `ret void`；非 void 函数补 `unreachable`（合法程序不应到达；g 已保证最后语句是 return，但防御性处理）。

#### 7.6.8 `printf`

这是最容易出错的语句，单独设计。

文法：`printf(StringConst {',' Exp}) ';'`

要求（文法说明）：

- `printf` 默认不换行；
- 格式符 `%d`/`%c`/`%s` 替换为对应值，普通字符原样输出；
- **先对所有参数求值，再执行输出逻辑**。

生成步骤：

1. 解码格式串（去掉首尾引号，处理 `\n` 等转义）；
2. 扫描格式串，切成若干段：普通文本段 / `%d` / `%c` / `%s`；
3. 按源码顺序**先** `genExpr` 所有实参，结果存入临时值列表（这一步会执行实参中的函数调用及其副作用）；
4. **再**按格式串顺序生成输出调用：
   - 普通文本段：加入字符串池，`call put_string(ptr @.str)`;
   - `%d`：`call put_int(i32 v)`;
   - `%c`：`call put_char(i8 v)`；
   - `%s`：`call put_string(ptr v)`；
5. `printf` 本身不生成 LLVM `printf` 调用；IR 中只有 `put_*`。

注意：

- 如果格式串以普通文本开头，文本输出发生在所有实参求值之后（符合“先求值再输出”）；
- 实参求值期间如果调用了会输出的函数，那些输出发生在 `printf` 文本之前，这是正确的（它们属于求值副作用）；
- 空文本段跳过；空格式串不产生调用；
- `%d` 的实参类型 int，`%c` char，`%s` char[]，语义阶段已保证。

### 7.7 全局变量、常量与字符串

**全局标量**：

```
@g = global i32 0            ; 无初值
@g = global i8 65            ; char 初值
```
初值必须是常量表达式（语义已检查）；`int` 用 I32，`char` 用 I8。

**全局数组**：

- `{...}` 初值：按元素常量填充，不足补零；
- 字符串初值（`char[]`）：按字节填充，不足补零；长度不足时截断；
- 无初值：`zeroinitializer`。

LLVM 形式：

```
@g = global [N x i32] [i32 1, i32 2, i32 0]
@s = global [N x i8] c"abc\00"
```

**全局常量**：

- 标量常量：不分配存储，使用处折叠为常量；
- 常量数组：分配全局存储（建议用 `global` 而不是 `constant`，因为 SysY 的类型系统允许把 `char[]` 传给非 const 数组形参；用 `constant` 可能在运行时写入时崩溃。语义上不应写常量，但保守生成更安全）。优化阶段可以把它标记为只读，前提是证明没有逃逸到可能写入的函数。
- 字符串字面量：`private unnamed_addr constant [N x i8] c"..."`；按内容去重。

**字符串解码**：

- 至少支持 `\n`；字符常量还支持 `\t \r \0 \\ \'`；字符串按文法只保证 `\n`，但实现可以统一处理常见转义；
- 字符串末尾补 `\0`（用于 `%s`/`put_string`）；
- `char[]` 初始化时，字符串的 `\0` 是否计入数组长度？按文法说明：复制字符串的字节序列，剩余补 0；若数组长度 N 小于字符串长度，只复制前 N 字节，不额外加 `\0`。因此初始化逻辑要区分“字符串字面量的有效字节数”和“是否补终止符”。

**静态局部变量**：

```
@.static.f.x.3 = internal global i32 0
```

- 名字包含函数名 + 变量名 + scopeId，保证唯一；
- 初值必须是常量（语义已检查），无初值则 0；
- 函数内所有引用直接使用该全局地址；
- 不参与跨函数的常量传播（可能有状态）。

### 7.8 函数 lowering

1. 从 `FuncDef.symbol` 取返回类型、形参类型；
2. 创建 `IrFunction`，入口块 `entry`；
3. 在 entry 块为每个形参建 `alloca`，并把 `Param` `store` 进去；
4. 生成函数体；
5. 若 entry/末尾块未终结，按返回类型补 `ret` / `unreachable`；
6. `main` 特殊处理：签名 `i32 @main()`，返回类型 I32。

形参的 ABI：

- `int` → I32；
- `char` → I8（与 `libsysy.ll` 的 `signext i8` 约定在 emit 层处理，见 9.4）；
- 数组 → `Ptr(T)`；数组实参传入首元素地址；
- 函数返回值 `char` → I8；`void` → Void。

### 7.9 中端错误处理

- 语义阶段无错误是前提；中端遇到“符号找不到 / 类型对不上 / 数组长度为负 / 操作数类型非法”等情况，说明前端有 bug：
  - 抛出 `CompileInternalException`（携带源码行号/节点信息）；
  - 驱动捕获后在 stderr 打印；
  - **不写出**目标文件（宁可平台判失败，也不输出错误代码）。
- 不在中端重复做用户级错误检查；否则会与前端诊断重复/冲突。

### 7.10 IR 不变量与 `IrVerifier`

`IrVerifier` 在 debug 模式下于构建后、每个 pass 后运行，检查：

1. 每个基本块恰好一个终结指令，且位于末尾；
2. `phi` 只出现在块首，incoming 的数量 = 前驱数量，且前驱存在；
3. 临时值单次定义、先定义后使用；
4. 指令操作数类型匹配（二元运算同类型、比较同类型、load/store 指针元素类型匹配）；
5. `alloca` 只在 entry 块（除非未来明确允许）；
6. `call` 的实参个数/类型与函数签名匹配；
7. `br/condbr` 目标存在；
8. 函数返回类型与 `ret` 匹配；`void` 值不被使用；
9. 全局/字符串引用存在。

验证失败视为编译器 bug，立即失败并打印 IR（调试模式），不继续优化/输出。

### 7.11 复杂度

- AST 遍历一次，表达式/语句各生成常数条指令；
- 每个函数 O(节点数 + 局部变量数)；
- 字符串池/符号映射用 `HashMap` 查找，输出时按插入顺序；
- 不做跨函数内联（除非后续可选 pass）。

### 7.12 中端测试

- **构建测试**：对每个 AST 节点类型构造最小程序，检查 IR 结构/指令数；
- **`IrVerifier`**：所有测试程序构建后必须通过；
- **快照测试**：固定遍历顺序后，IR 文本可做 golden 比较（格式稳定）；
- **执行测试**：见第 11 章（与 gcc 参考实现对比）。

---

## 8. 代码优化设计（✅ 框架已实现；当前只做常量折叠）

> **v1.1 实现状态**：`sysy/opt/IrPass` + `Optimizer` + `ConstantFoldingPass` 已实现，
> 通过 `--opt/-O1/-O2` 开启，默认 `-O0`。当前 pass 只折叠操作数全为常量的
> 算术/比较/zext/trunc，并替换使用处；除法/取余遇 0、`INT_MIN / -1` 不折叠。
> 本章其余优化（mem2reg、DCE、循环优化等）仍是后续扩展点。

### 8.1 目标与约束

**目标**：

- 在不改变可观察行为的前提下，减少指令数、内存访问、分支数；
- 为常见循环/数组/函数调用场景带来可测量的性能提升；
- 优化过程可关闭、可单步、可验证。

**可观察行为**包括：

- 标准输出（`put_*`/`printf` 的字节序列与顺序）；
- 程序返回值（`main` 的返回值）；
- 输入读取的顺序与次数（`get_*` 的调用）；
- 不涉及未定义行为的程序，其所有合法执行结果。

**必须保守处理的语义点**：

1. **短路求值**：`&&`/`||` 右侧的副作用不能提前/无条件执行；
2. **`printf` 求值顺序**：所有实参先求值，再输出；调用顺序不能重排；
3. **函数调用**：可能读写全局变量/数组/静态局部，默认视为有副作用，不能随意删除/重排/跨调用 CSE；
4. **数组别名**：数组形参可能指向同一块内存；`load/store` 默认可能别名，不能随意 CSE/重排；
5. **char 无符号 8 位回绕**：常量折叠/强度削弱必须按模 256；
6. **int 32 位**：常量折叠按 32 位；除零、`INT_MIN / -1` 不折叠；
7. **未初始化局部变量**：值未定义，优化不能假设为 0；
8. **static 局部**：跨调用保持状态，不能当作每次调用重新初始化；
9. **未定义行为**：不利用 UB 做激进优化；测试程序应避免 UB。

### 8.2 Pass 框架

```java
public interface Pass {
    String name();
    boolean run(IrModule module);   // 返回是否修改了 IR
}

public final class PassManager {
    public PassManager(List<Pass> pipeline, int maxIterations) { ... }
    public void run(IrModule module) {
        for (int i = 0; i < maxIterations; i++) {
            boolean changed = false;
            for (Pass p : pipeline) changed |= p.run(module);
            if (!changed) break;
        }
    }
}
```

设计要点：

- pass 只通过 IR 公共接口修改，不直接改 AST；
- 返回 `changed` 供固定点迭代；pass 内不自行循环到不动点（由 `PassManager` 统一控制，避免嵌套死循环）；
- 分析结果（CFG/支配树/use-def）按需构建，修改后失效；简单起见，每个 pass 开头重新构建需要的分析；
- `maxIterations` 默认 20，防止 pass 之间振荡；达到上限时停止并运行 verifier；
- `-O0` 不注册任何 pass，但仍运行 verifier；
- `-O1` = P0；`-O2` = P0 + P1；P2 可选，默认关闭或只在 `-O3` 开启。

### 8.3 分析

| 分析 | 用途 | 实现 |
|---|---|---|
| CFG | 前驱/后继、可达性 | 遍历基本块终结指令 |
| 支配树 | mem2reg、LICM | Cooper-Harvey-Kennedy 或 Lengauer-Tarjan；课程规模用前者足够 |
| use-def | DCE、复制传播 | 遍历指令，记录每个 temp 的定义与使用 |
| 循环信息 | LICM、归纳变量 | 回边 + 自然循环；可选 |
| 常量格 | 常量传播/SCCP | `UNDEF / CONST / NAC` 三值格 |
| 副作用摘要 | DCE/CSE/重排 | 保守：call/store 有副作用；load 可能读内存 |

### 8.4 Pass 目录

#### P0：基础且必须正确

| Pass | 变换 | 说明 |
|---|---|---|
| `ConstantFold` | 常量操作数 → 常量结果 | 算术/比较/转换；char 模 256；跳过除零、`INT_MIN/-1` |
| `ConstantProp` | 用已知常量替换 temp 使用 | SSA 下简单；phi 所有 incoming 相同则折叠 |
| `CopyProp` | 消除 `copy` / 合并 phi 的等价值 | 保守处理类型 |
| `AlgebraicSimplify` | `x+0`、`x*1`、`x*0`、`x-0`、`x/1`、`x%1`、`!!x`、`-(-x)` 等 | 不化简可能除零的表达式；不改变副作用 |
| `DCE` | 删除无副作用且结果未使用的指令 | 保留 call/store/终结指令；alloca 无使用可删 |
| `SimplifyCFG` | 折叠常量条件分支、删除不可达块、合并空块/单前驱单后继块、跳转线程化 | 不破坏 phi；合并时更新 phi incoming |
| `RemoveTrivialPhi` | 单 incoming 或全部相同 incoming 的 phi → 值 | 与 SimplifyCFG 配合 |

#### P1：常见性能优化

| Pass | 变换 | 说明 |
|---|---|---|
| `Mem2Reg` | 非取址标量 alloca → SSA temp + phi | 需要支配树/支配边界；数组/取址变量不提升；提升后大量 load/store 消失 |
| `GVN/CSE` | 删除重复的纯表达式 | 局部值编号先做；全局 CSE 需要支配关系；load 不做（除非证明无别名） |
| `StrengthReduce` | `x * 2^k` → `shl`；无符号 `x / 2^k` → `lshr`；`x % 2^k` → `and` | 有符号除法需要修正序列，先只做无符号/可证明非负；char 用 I8 |
| `LICM` | 循环不变量外提 | 只提纯、不会 trap 的指令；不移动 call/store/load（除非证明） |
| `DeadStore` | 删除被后续 store 覆盖且无读取的 store | 仅限非逃逸局部槽；需要别名保守 |

#### P2：可选增强

| Pass | 变换 | 说明 |
|---|---|---|
| `GlobalConstProp` | 全局常量/字符串去重 | 模块级 |
| `Inline` | 小函数内联 | 非递归、体积阈值；注意 static 局部和递归 |
| `IndVarSimplify` | 归纳变量强度削弱 | 循环数组访问指针化 |
| `LoopUnroll` | 小循环展开 | 阈值控制，避免代码膨胀 |
| `TailCall` | 尾递归/尾调用 | 可选，LLVM 也能做 |

**不做**：复杂别名分析、向量化、跨过程常量传播、基于 profile 的优化。

### 8.5 典型 pass 算法要点

#### 8.5.1 常量折叠

对每条指令：

- 二元算术：两个操作数都是 `ConstInt`：
  - int：Java `int` 运算（32 位回绕）；`sdiv/srem` 先检查除数 0、`MIN/-1`；
  - char：值 0..255；`add/sub/mul` 取模 256；`udiv/urem` 无符号；
- 比较：按类型选择有符号/无符号比较，结果 0/1；
- 转换：`trunc` 取低 8 位；`zext` 0..255；
- 用 `ConstInt` 替换指令，记录 changed；DCE 删除原指令。

#### 8.5.2 常量传播

SSA 下：

- 建立 temp → 常量映射；
- 遍历指令，若操作数是已知常量则替换；
- 对 phi：若所有 incoming 都是同一常量，替换；若只有一个 incoming，替换为该值（trivial phi）；
- 迭代到不动点（由 `PassManager` 控制）。

#### 8.5.3 DCE

- 以“有副作用的指令（store/call）+ 终结指令”为活跃根，反向标记它们使用的操作数为 `used`；
- 对每条有结果且无副作用的指令：若结果不在 `used`，删除；删除后的指令**不会**再把其操作数标记为 used（否则会错误地保留死代码）；
- 被保留下来的指令，其操作数继续标记为 `used`；
- 迭代到不动点；
- 不要删除 `alloca` 如果它的地址被用于 load/store（先看 use）；无使用的 alloca 可删。

#### 8.5.4 SimplifyCFG

- 删除从 entry 不可达的块；
- 常量条件 `condbr` → `br`；
- 目标块只有一条 `br` → 跳转线程化；
- 单前驱/单后继块合并（注意 phi）；
- 删除空块（保留 label 语义）；
- 不能合并会改变 `phi` 前驱集合的块，除非同步更新 phi。

#### 8.5.5 Mem2Reg

- 找出“可提升”的 alloca：只被 load/store 使用，地址没有被 GEP/传参/其它指令使用；
- 标量（I32/I8），不是数组；
- 用支配边界插入 phi（经典 SSA 构造）；
- 重命名：沿支配树遍历，维护当前值栈；
- 替换 load 为当前值，store 更新当前值；
- 删除 alloca/load/store；
- 数组/取址变量保持内存形式。
- 这是可选但高收益的 pass；实现前先用 `IrVerifier` 和差分测试保证正确性。

#### 8.5.6 CSE / GVN

- 局部值编号：每个基本块内，对纯指令（算术/比较/转换/gep）计算 `(op, type, operands)` 的键；重复则用已有 temp 替换；
- 全局 CSE：需要支配关系；只在支配该点的位置复用；
- **不 CSE**：load（可能被 store/call 改变）、call、phi（用专门的 phi 简化）；
- 交换律：`add/mul/eq/ne` 可以规范化操作数顺序；`sub/div` 不行。

#### 8.5.7 强度削弱

- `x * 2^k` → `x << k`（整数/char）；
- 无符号 `x / 2^k` → `x >> k`（逻辑右移）；
- 无符号 `x % 2^k` → `x & (2^k - 1)`；
- 有符号 int 除法：先不做，或生成 `(x + ((x >> 31) & (2^k-1))) >> k` 修正序列；需要额外指令，收益有限；
- char 的乘/除/模都按无符号 8 位处理；结果 I8；
- 只在 `k` 是常量且 `0 <= k < 位宽` 时应用。

### 8.6 Pass 顺序

推荐的 `-O1`：

```
SimplifyCFG
ConstantFold
ConstantProp
CopyProp
AlgebraicSimplify
DCE
RemoveTrivialPhi
SimplifyCFG
```

推荐的 `-O2`：

```
SimplifyCFG
Mem2Reg            // 先做，后面的优化才有意义
ConstantFold
ConstantProp
CopyProp
AlgebraicSimplify
DCE
CSE
StrengthReduce
DCE
SimplifyCFG
（可重复到不动点）
```

`-O0`：无 pass。

### 8.7 优化正确性保障

1. 每个 pass 后运行 `IrVerifier`（debug）；
2. 所有执行测试在 `-O0` / `-O1` / `-O2` 下输出必须一致；
3. 对优化前后的 IR 做差分：不仅比较最终输出，还可以比较关键函数的指令数/分支数；
4. 任何“不确定”的优化一律不做（宁可少优化，不可错优化）；
5. 优化 pass 不得依赖未定义行为；不得删除可能触发陷阱的指令（除零等），除非能证明不会发生；
6. 不跨 `call` 做内存 CSE/常量传播（除非有副作用摘要证明安全）；
7. 不重排 `printf`/`put_*`/`get_*` 与其它有副作用调用。

### 8.8 优化测试与度量

- **差分测试**：同一程序 `-O0` vs `-O1` vs `-O2`，比较 stdout、返回码、输入消耗；
- **IR 结构测试**：固定输入，检查某条指令是否被折叠/删除；
- **基准**：循环求和、数组遍历、递归、switch、字符串输出；记录静态指令数、基本块数、运行时间；
- **回归**：每次新增 pass，跑全部测试 + 差分；任何不一致立即回滚。

### 8.9 调试设施

- `--print-ir=before|after|all`：打印 IR；
- `--opt-pass=NAME`：只运行指定 pass；
- `--verify-ir`：每个 pass 后验证（debug 默认开）；
- `--stats`：输出每个 pass 的修改次数、指令数变化；
- 优化日志只写 stderr 或调试文件，不污染平台要求的输出文件。

---

## 9. 目标代码生成设计（✅ LLVM IR emitter + MIPS 后端已实现）

### 9.1 目标与 LLVM 方言

当前提交方向 `config.json` 指定 `objectCode = MIPS`：`IrModule` 既翻译成**文本 LLVM IR**
（`llvm_ir.txt`，可与课程 `libsysy.ll` 链接运行），也直接降低为 MIPS 汇编（`mips.txt`，9.10）。

以课程下发的 `LLVM题目说明.txt` 为准（**类型化指针**，而不是新版 opaque `ptr`）：

- `target triple = "x86_64-pc-linux-gnu"`；
- `target datalayout = "e-m:e-p270:32:32-p271:32:32-p272:64:64-i64:64-i128:128-f80:128-n8:16:32:64-S128"`；
- 指针写成 `i8*` / `i32*` / `[N x i32]*`；
- 运行时库声明（与题目说明逐字一致）：
  - `declare i8 @get_char()`
  - `declare i32 @get_int()`
  - `declare void @get_string(i8* %0, i32 %1)`
  - `declare void @put_int(i32 %0)`
  - `declare void @put_char(i8 %0)`
  - `declare void @put_string(i8* %0)`

设计上把这些差异集中在 `LlvmEmitter` 的“类型映射/声明生成”部分；如果平台 LLVM 版本不同，只改这一处。
`tools/run_llvm_jit_tests.py` 还会把生成的 IR 交给 llvmlite JIT 执行，验证语义而不只是语法。

### 9.2 模块结构

```llvm
; 头部注释（可选）
target datalayout = "..."
target triple = "x86_64-pc-linux-gnu"

; 字符串常量
@.str0 = private unnamed_addr constant [N x i8] c"...\00", align 1

; 全局变量
@g = global i32 0

; 运行时库声明（题目说明规定的原型）
declare i8 @get_char()
declare i32 @get_int()
declare void @get_string(i8* %0, i32 %1)
declare void @put_int(i32 %0)
declare void @put_char(i8 %0)
declare void @put_string(i8* %0)

; 用户函数
define i32 @main() {
entry:
  ...
}
```

约定：

- 用户函数用 `define`（外部可见）；`main` 必须是 `i32 @main()`；
- 静态局部变量用 `internal global`；
- 字符串常量用 `private unnamed_addr constant`；
- 全局数组/常量数组按 7.7 生成；
- 输出的全局符号名不能与 `libsysy.ll` 的符号冲突（用户不能定义 `get_int` 等，文法已保证）。

### 9.3 类型映射

| 内部 IR | LLVM IR | 说明 |
|---|---|---|
| `I32` | `i32` | int |
| `I8` | `i8` | char |
| `Ptr(T)` | `T*` | 类型化指针（如 `i8*`、`i32*`、`[N x i32]*`） |
| `Array(n, T)` | `[n x T]` | 全局数组/alloca |
| `Void` | `void` | 函数返回 |
| `Func(ret, params)` | 函数签名 | 调用/声明 |

**char 的 ABI**：

- 内部所有 char 值用 `i8`；
- 调用 `put_char` 时按 `i8 signext` 传递；声明为 `declare void @put_char(i8 signext)`；
- `get_char` 返回 `signext i8`；使用时按无符号 char 处理（比较用 `ult` 等，转 int 用 `zext`）；
- 用户函数之间传递 char：签名的形参/返回类型用 `i8`，可以按需加 `signext`；建议与库函数一致，统一加 `signext`，减少 ABI 差异；
- 不要对 char 做有符号扩展来“转 int”；必须 `zext`（char 是无符号 8 位）。

### 9.4 指令映射

| 内部 IR | LLVM IR | 备注 |
|---|---|---|
| `add/sub/mul` | `add/sub/mul` | 类型 I32 或 I8 |
| `sdiv/srem` | `sdiv/srem` | int |
| `udiv/urem` | `udiv/urem` | char |
| `icmp pred` | `icmp pred` + `zext i1 to i32` | 内部结果 I32 0/1；条件分支可直接用 i1 |
| `zext/trunc` | `zext/trunc` | char↔int |
| `alloca T` | `alloca T` | entry 块 |
| `load T, addr` | `load T, T* %p` | 类型化指针 |
| `store v, addr` | `store T v, T* %p` | 同上 |
| `gep` | `getelementptr inbounds ...` | 见 9.5 |
| `call` | `call ...` | 见 9.4.1 |
| `br/condbr` | `br` / `br i1` | condbr 的 I32 条件需 `icmp ne 0` |
| `ret` | `ret` | |
| `unreachable` | `unreachable` | |

#### 9.4.1 条件与 i1

内部 IR 的 `condbr` 接受任意 I32/I8 值（非零为真）。emit 时：

- 若条件已经是 `icmp` 的结果（内部 I32 0/1），可以 emit `%c = icmp ne i32 %v, 0` 再 `br i1 %c`；
- 简单实现：统一 emit `%c = icmp ne <type> %v, 0`，再 `br i1 %c`；多一条比较，优化阶段可消掉；
- `icmp` 指令本身在 LLVM 产生 i1；如果内部把 `icmp` 结果当 I32 用，emit 时要在后面接 `zext i1 %cmp to i32`；如果只用于 `condbr`，可以省掉 zext（由 emitter 做 use 分析）。为简化，先统一 zext，后续再优化。

#### 9.4.2 调用

- 用户函数：按签名 emit；
- 运行时库：
  - `put_int(i32)`；
  - `put_char(i8 signext)`；
  - `put_string(ptr)`；
  - `get_int()` → i32；
  - `get_char()` → signext i8；
  - `get_string(ptr, i32)`；
- 实参顺序按 IR；
- 数组实参是 `i8*` / `i32*`（数组对象先 GEP 到首元素）；
- `void` 调用作为语句，直接 emit `call void ...`。

### 9.5 数组与 GEP

内部 IR 区分两种地址：

1. **数组对象地址**（`Ptr(Array(n,T))`）：全局数组变量或 local `alloca [n x T]`；
   - 元素地址：`getelementptr inbounds [n x T], [n x T]* %base, i32 0, i32 %idx`；
   - 首元素地址（decay）：`getelementptr inbounds [n x T], [n x T]* %base, i32 0, i32 0`；
2. **元素指针**（`Ptr(T)`）：数组形参、首元素地址；
   - 元素地址：`getelementptr inbounds T, T* %p, i32 %idx`。

字符串常量：类型 `[N x i8]`；传给 `put_string` 时用
`getelementptr inbounds [N x i8], [N x i8]* @.str, i32 0, i32 0` 得到 `i8*`。

### 9.6 名字与格式化

- 源码标识符只含 `[A-Za-z0-9_]`，是合法 LLVM 名字；
- 全局以 `@` 开头，局部/临时以 `%` 开头；
- 标签：`L0:`，引用 `label %L0`；
- 字符串标签以 `.str` 开头，合法；
- 一行一条指令，缩进两个空格；
- 基本块标签单独一行；
- 可选注释 `; line N`（debug 模式），正式输出保持稳定；
- 文件末尾保证换行。

### 9.7 输出与链接

暂定输出文件：`llvm_ir.txt`（集中常量）。生成后可用：

```bash
# 语法验证
llvm-as llvm_ir.txt -o /dev/null

# 与运行时库链接（具体 clang 版本按环境调整）
clang -x ir llvm_ir.txt libsysy.ll -o prog
./prog < input.txt
```

注意：

- `libsysy.ll` 已包含 `target triple`/`datalayout`；我们的模块应与其一致，避免链接警告；
- 不要在 IR 中使用 `printf`；`printf` 已在 IR 生成阶段展开为 `put_*`；
- 不要依赖 `main` 之外的入口；
- 平台若用 `lli` 而不是 `clang`，确保不使用 `lli` 不支持的构造。

### 9.8 备选目标

- **MIPS**：已实现（9.10），复用同一份 IR/优化；
- **直接 LLVM 文本**：不选；原因见 7.1；
- **LLVM C++ API**：Java 实现无法使用，且平台要求 Java。

### 9.9 后端测试

- `llvm-as` 语法验证；
- `clang` 链接并运行；
- 与 gcc + `libsysy.c` 的参考输出逐字节比较；
- 重点用例：char 边界、数组、短路、switch 贯穿、static、printf、递归、字符串初始化；
- 本地 `tools/run_llvm_jit_tests.py` 用 llvmlite 把 llvm_ir.txt JIT 执行并比较 main 返回值。
- 见第 11 章。

### 9.10 MIPS 后端（✅ 已实现）

**目标**：把同一份 `IrModule` 降低为 MIPS32 汇编，输出 `mips.txt`，在 MARS 上可直接运行。

**调用约定（本编译器自定义，所有函数一致）**

- 参数 0–3 放 `$a0`–`$a3`；第 5 个起由调用者在 `$sp` 下方连续存放，`jal` 前
  `addiu $sp,$sp,-4*n`，返回后恢复；被调者在 prologue 之后从 `frameSize + 4*(i-4)($sp)`
  读入并复制到自己的形参槽。
- 返回值放 `$v0`；char 返回值统一 `andi 0xff` 归一化。
- 每个函数帧固定保存 `$ra/$fp`，所有临时值、局部变量、形参槽都在帧内；
  调用时先求值全部实参到槽，再装载寄存器，避免表达式求值破坏参数寄存器。
- `main` 的 `return` 用 MARS 17 号系统调用退出（`$a0` = 返回值）。

**运行时库（MARS 系统调用）**

| SysY 函数 | 系统调用 |
|---|---|
| `get_int` | 5（read integer） |
| `get_char` | 12（read character，结果 `andi 0xff`） |
| `get_string` | 8（read string；`max_len <= 0` 直接跳过，与 libsysy 语义一致） |
| `put_int` | 1 |
| `put_char` | 11 |
| `put_string` | 4 |

**指令选择**

- int：`addu/subu/mul`、`div/mflo/mfhi`（有符号）；
- char：先按 32 位运算再 `andi 0xff`（模 256 回绕）；除法/取余用 `divu`，比较用 `sltu`；
- 比较结果统一 0/1：`eq/ne` 用 `xor` + `sltiu/sltu`，关系用 `slt/sltu` + `xori`；
- 数组/GEP：元素大小 4 时 `sll 2`，char 数组不加偏移；
- load/store：int/指针用 `lw/sw`，char 用 `lbu/sb`（char 无符号）；
- 数据段：int `.word`，char/字符串 `.byte`（按有符号 -128..127 输出，避免 MARS 警告）；
  static 局部用模块级标签，初值在编译期求值。

**栈帧布局**

```
高地址
  +------------------+  <- 调用者的 $sp（被调者的栈参数区）
  | 第 5+ 个参数 ... |
  +------------------+  <- 被调者 prologue 后 $sp + frameSize
  |   $ra / $fp      |  frameSize-4 / frameSize-8
  +------------------+
  |  临时值/局部槽    |  0 .. frameSize-9
  +------------------+
低地址                  <- 当前 $sp
```

**正确性验证**

- `tools/run_codegen_tests.py`：81 个用例，LLVM 校验 + MARS 运行 + 期望输出比对，
  并支持 `--opt-diff` 比较 O0/O1；
- 另外用随机程序与 gcc（`-fwrapv`）参考实现做过差分测试（开发期，100 例通过）；
- 前端错误恢复仍由 `tools/mutation_sweep.py` 回归。

**优化接口**：`MipsEmitter` 把“值 → 栈槽”的分配集中在 `Frame` 内部类，后续寄存器分配/
mem2reg 只需替换这里；`sysy/opt` 的 pass 与 `-O0/-O1/-O2` 开关已预留。

---

## 10. 编译驱动与输出设计

### 10.1 当前驱动

`Compiler.main`：

1. 解析命令行（`--input/-i`、`--verbose/-v`、`--opt/-O1/-O2/-O0`）；
2. 读 `testfile.txt`（按行读，补 `\n`；平台样例为 UTF-8。当前实现用 `FileReader` 的平台默认编码，若本地文件/控制台编码不同，应显式指定 UTF-8）；
3. `new Diagnostics()`；
4. `Lexer.tokenize()`；
5. `Parser.parseCompUnit()`；
6. `SemanticAnalyzer.analyze()`；
7. 无错时：`IrBuilder.build()` → `Optimizer.optimize(level)` → `IrVerifier.verify()` →
   `LlvmEmitter` / `MipsEmitter`；
8. 有错 → `writeErrorFile(...)`；无错 → `symbol.txt` + `llvm_ir.txt` + `mips.txt`；
9. 运行前先删除旧的 `error.txt` / `symbol.txt` / `llvm_ir.txt` / `mips.txt`，避免读到上次结果。

### 10.2 命令行参数（已实现）

| 参数 | 含义 | 默认 |
|---|---|---|
| `--input/-i <文件>` | 指定输入文件 | `testfile.txt` |
| `--verbose/-v` | 打印写出的文件摘要 | 关闭 |
| `--opt/-O1` | 开启优化（当前为局部常量折叠） | 关闭 |
| `-O2` | 预留更高级别 | 同 O1 |
| `-O0` | 关闭优化 | 默认 |

**输出矩阵（无错误时同时写出）**：

| 文件 | 内容 |
|---|---|
| `symbol.txt` | 作用域编号 名字 类型 |
| `llvm_ir.txt` | LLVM IR（类型化指针，运行时库仅声明） |
| `mips.txt` | MIPS32 汇编（MARS 系统调用） |

- 有错时永远不写目标代码，只写 `error.txt`；
- 每次运行先删除上一次可能产生的旧文件；
- 写文件用 UTF-8 无 BOM、`\n` 换行；`error.txt` 保持纯 ASCII；
- `--verbose` 只影响控制台，不影响文件内容。

### 10.3 退出码

- 正常完成（无论是否有编译错误）：退出码 0；平台以文件内容判分，不依赖退出码；
- 输入文件读不到：stderr 提示，退出码非 0；
- 内部编译器错误：stderr 打印堆栈/IR 摘要，退出码非 0，不写目标文件。

### 10.4 Java 8 与平台兼容

- 不使用 `var`、`record`、文本块、`List.of`、`Map.of`、switch 表达式等 Java 9+ 语法；
- 使用 `ArrayList`、`HashMap`、`LinkedHashMap`、`StringBuilder`；
- 源码 UTF-8；运行时错误信息保持 ASCII，避免 Windows 控制台代码页问题；
- 不依赖当前工作目录之外的路径；
- 新增类放在 `sysy/` 下，`make_submission.py` 会自动收集并去包名。

### 10.5 提交打包

```bash
python tools/make_submission.py          # 生成 submit/ 并编译+跑样例
python tools/make_submission.py --zip    # 额外生成 Compiler_submit.zip
```

脚本职责：

1. 收集根目录 `Compiler.java` + `sysy/**/*.java`；
2. 删除 `package` 声明与 `import sysy.*`；
3. 复制 `config.json`、`testfile.txt`；
4. 用 `javac -encoding UTF-8` 编译；
5. 在样例上运行，确认产出 `error.txt`/`symbol.txt`（后续阶段要相应调整“产出检查”）。

**新增中端/后端类后必须重新跑该脚本**；否则平台收到的仍是旧版本。

---

## 11. 测试与验证策略

### 11.1 测试层次

| 层次 | 对象 | 手段 | 通过标准 |
|---|---|---|---|
| 单元 | 词法器 | token 序列/行号 | 与手写期望一致 |
| 单元 | 解析器 | AST 结构 | 节点类型/children/字段正确 |
| 单元 | 语义分析 | error.txt / symbol.txt | 每个错误码至少一个用例；行号/码正确 |
| 单元 | IrBuilder | IR 结构 | `IrVerifier` 通过；关键指令存在 |
| 单元 | 优化 pass | IR 前后 | 指定指令被折叠/删除；验证器通过 |
| 集成 | 前端 | 样例程序 | mutation sweep 全绿 |
| 集成 | 代码生成 | 运行结果 | 与 gcc 参考逐字节一致 |
| 集成 | 优化 | `-O0` vs `-O1/-O2` | 输出/返回码一致 |
| 提交 | 拍平目录 | `make_submission.py` | 编译通过、样例产出正确 |

### 11.2 前端回归

**mutation sweep**（`tools/mutation_sweep.py`）：

- 对 `tools/samples/*.sy` 逐个删除 `;` / `)` / `]` / `&|` 的一半；
- 期望：恰好一条错误，行号和错误码匹配；
- 跳过“任何编译器都判不出来”的情况（下一行行首是 `;`、删除整行空语句）；
- 用途：改词法/语法/错误恢复后必跑，防止连锁报错回归。

**语义错误用例**：

- 每个错误码 a–n 至少一个用例；
- 每个用例只包含一个错误，期望 `error.txt` 恰好一行；
- 再构造“多错误程序”，确认按行号输出、同行只留一条、无连锁；
- 对 `symbol.txt` 用例，覆盖全局/函数/形参/嵌套块/static/const/数组/函数类型名。

**差分**：

- 重构或改前端时，用旧版本/备份版本在全部样例上比较 `error.txt` / `symbol.txt` 的逐字节输出；
- 任何差异都要解释（是修复还是回归）。

### 11.3 中端/后端测试

**IR 验证**：

- 每个测试程序构建后必须通过 `IrVerifier`；
- 每个优化 pass 后（debug）必须通过。

**执行测试（核心）**：

对每个 `.sy` 程序：

1. 用 gcc + `libsysy.c` 编译参考程序，运行得到 `ref.out` / `ref.ret`；
2. 用本编译器生成 LLVM IR，`clang` 链接 `libsysy.ll`，运行得到 `our.out` / `our.ret`；
3. 比较 stdout、返回码；有输入的程序比较输入消耗（如果可观测）；
4. 分别在 `-O0`、`-O1`、`-O2` 下重复，结果必须一致。

**测试矩阵**：

| 特性 | 用例要点 |
|---|---|
| int 算术 | 加减乘除模、负数、优先级、括号 |
| char | 0/127/128/255、回绕、与 int 的显式转换、比较 |
| 数组 | 全局/局部、初始化/不初始化、部分初始化、字符串初始化、传参、元素赋值 |
| 函数 | 无参/多参、递归、void/int/char 返回、数组参数 |
| 控制流 | if/else、while、嵌套、break/continue |
| switch | case/default、贯穿、default 在中间、嵌套 switch、switch 内 break/continue |
| 短路 | `0` 与调用、`1` 或调用、嵌套逻辑、副作用顺序 |
| printf | `%d/%c/%s`、多参数、文本段、先求值后输出 |
| static | 无初值、有初值、跨调用保持、不同函数同名 |
| 常量 | 全局/局部 const、const 数组、数组长度常量表达式 |
| 运行时库 | get_int/get_char/get_string/put_* |

**边界/回归**：

- `char` 255+1=0、0-1=255；
- `int` 最大/最小值附近的常量折叠；
- 空数组初始化 `{}`、字符串正好填满/截断/补零；
- 数组长度 1；
- 大量局部变量/嵌套块（命名冲突）；
- 递归深度（栈）；
- 平台样例（如果有）全量跑。

### 11.4 优化测试

- 差分：同一程序 `-O0` vs `-O1` vs `-O2`，stdout/返回码必须一致；
- 结构：固定输入，检查 `ConstantFold` 后常量指令数下降、`DCE` 后无用指令消失、`CSE` 后重复表达式消失；
- 性能：循环/数组基准的指令数与运行时间，记录优化前后对比；
- 回归：新增 pass 必须跑全部执行测试 + 差分；任何不一致先回滚。

### 11.5 测试数据管理

建议目录（后续）：

```
tests/
├── semantic/      错误码用例（.sy + expected error.txt）
├── codegen/       执行用例（.sy + .in + expected stdout）
├── opt/           优化结构用例
└── run_tests.py   统一驱动（编译、运行、比较）
```

现有 `tools/samples/` 保留给 mutation sweep；新增样例不要破坏它。

### 11.6 提交流程检查清单

- [ ] `python tools/mutation_sweep.py` 全绿；
- [ ] 前端错误/符号用例全绿；
- [ ] 代码生成执行测试全绿（若已实现）；
- [ ] `-O0/-O1/-O2` 差分一致；
- [ ] `python tools/make_submission.py` 编译并跑通样例；
- [ ] `submit/` 中没有 `package` / `import sysy.*`；
- [ ] `config.json` 的 `objectCode` 与当前阶段目标一致；
- [ ] 输出文件名与平台要求一致；
- [ ] 正式提交保持诊断消融开关默认值。

---

## 12. 风险、约束与备选方案

### 12.1 技术风险

| 风险 | 影响 | 缓解 |
|---|---|---|
| LLVM 方言/版本不匹配（typed vs opaque pointer、属性） | IR 无法解析/链接 | 以 `libsysy.ll` 为准；emit 集中映射；用 `llvm-as`/`clang` 验证 |
| char ABI（signext/zeroext）不一致 | `%c`/`get_char` 结果错误 | 统一用 i8 + signext 匹配库；边界测试 127/128/255 |
| `printf` 先求值后输出 | 输出顺序错误 | IR 生成分两步：先求值所有实参，再 emit `put_*`；专门测试 |
| switch 贯穿 | 控制流错误 | 按源码顺序布局 case 块，块尾自然落到下一块；测试 default 在中间/无 break |
| static 局部 | 状态不保持 | 提升为模块级 global；唯一命名；跨调用测试 |
| 优化改变副作用顺序 | 输出/行为错误 | 保守副作用模型；call/store 不重排；差分测试 |
| 数组别名 | CSE/重排错误 | 默认可能别名；不做跨 store/call 的 load CSE |
| char 回绕 | 常量折叠错误 | 所有 char 常量运算模 256；无符号比较/除法 |
| 前端运算符/符号信息缺失 | IR 无法生成 | 6.11 的契约补齐作为中端前置任务 |
| 输出不确定 | 差分困难/平台不稳定 | 固定遍历顺序、固定编号、稳定排序 |
| 输入编码 | 本地中文注释/字符串被错误解码 | 平台以 UTF-8 为准；如需本地验证，显式用 UTF-8 读取 `testfile.txt` |
| Java 8 兼容 | 平台编译失败 | 禁用新语法/API；提交前用 JDK 8 编译 |
| 编译时间/内存 | 大样例超时 | pass 固定点上限；避免 O(n²) 算法；按需分析 |

### 12.2 设计决策记录（ADR）

| 编号 | 决策 | 理由 | 备选 |
|---|---|---|---|
| ADR-1 | 递归下降 | 错误恢复可控、无工具链依赖 | LL(1)/LR 生成器 |
| ADR-2 | 通用 ASTNode | 节点少、扩展快 | 每节点一个类/访问者 |
| ADR-3 | LLVM 风格内存 IR（类型 + CFG + 临时值 + GEP） | 目标无关、可优化、可测试，文本可直接作为 LLVM IR 输出 | 直接拼接 LLVM 文本；或完整 SSA |
| ADR-4 | 变量/形参一律 alloca + load/store，不使用 phi | 降低 lowering 与后端复杂度；后续可 mem2reg | 直接生成完整 SSA |
| ADR-5 | 保守优化（当前只做局部常量折叠） | 正确性优先，避免误编译 | 激进别名分析/重排 |
| ADR-6 | LLVM 类型化指针（`i8*`/`i32*`） | 与课程 `LLVM题目说明.txt` 的原型一致，兼容旧 LLVM | opaque pointer（需新版 LLVM） |
| ADR-7 | Java 8 + 无第三方库 | 平台约束 | 使用 LLVM Java 绑定/生成器 |

### 12.3 备选方案

- **如果课程下一阶段要求直接输出 LLVM IR，而不需要自定义 IR**：可以跳过 `sysy/ir` 的优化层，直接在 `IrBuilder` 内构造 LLVM 文本；但本文档建议保留 IR，因为它让优化和测试更容易；最坏情况下把 `LlvmEmitter` 简化成“边生成边输出”。
- **MIPS 目标（已选择）**：保留 IR/优化，新增 `MipsEmitter`；char 按无符号 8 位、数组按元素大小计算地址、运行时库全部用 MARS 系统调用。
- **如果平台 LLVM 版本支持 opaque pointer**：只需把 `LlvmEmitter` 的类型打印从 `T*` 改为 `ptr`（并调整运行时声明），IR/优化不变；当前按题目说明保持类型化指针。

### 12.4 待确认事项

以下是截至 v1.1 由课程说明确认/已实现的约定：

1. **输出文件名**：LLVM 方向为 `llvm_ir.txt`，MIPS 方向为 `mips.txt`（本工程两者都输出）；
2. **LLVM 方言**：按 `LLVM题目说明.txt` 使用类型化指针 `i8*` / `i32*`，运行时库只声明、不定义；
3. **中间代码**：本工程直接输出 LLVM IR 文本，同时保留内存 `IrModule` 供优化与 MIPS 后端使用；
4. **优化**：框架与 `-O0/-O1/-O2` 开关已就绪；当前 O1/O2 只做局部常量折叠，后续按课程要求扩展；
5. **`config.json`**：当前提交方向为 `MIPS`。

---

## 13. 实施计划与里程碑

| 里程碑 | 内容 | 退出标准 | 状态 |
|---|---|---|---|
| M0 前端 | 词法/语法/语义、诊断、symbol.txt | mutation sweep 全绿；错误/符号用例通过 | ✅ |
| M1 中端准备 | 6.11 的运算符/符号/常量标注；`ConstEvaluator`；IR 数据结构 + `IrVerifier` | 前端输出逐字节不变；IR 验证器可用 | ✅ |
| M2 未优化代码生成 | 表达式/语句/全局/函数 lowering；LLVM emitter；MIPS 后端；运行时库 | 代码生成用例与 gcc/MARS 一致；LLVM 校验通过 | ✅ |
| M3 基础优化 | P0 pass（常量折叠/传播、DCE、SimplifyCFG） | `-O0/-O1` 差分一致；指令数下降 | ✅（常量折叠） |
| M4 进阶优化 | Mem2Reg、CSE、强度削弱、LICM（可选） | `-O2` 差分一致；基准有提升 | 🚧 |
| M5 硬化与提交 | 边界用例、性能、打包、文档 | 提交目录编译运行通过；平台样例通过 | ✅ |

**实施顺序原则**：

1. 先让“未优化路径”完全正确，再加优化；
2. 每加一个 pass，先跑 `IrVerifier`，再跑差分；
3. 前端契约补齐（M1）必须早于 IR lowering，否则运算符信息丢失会导致返工；
4. 目标代码输出先求“能链接运行”，再求“好看/优化”。

---

## 附录 A：错误码速查

| 码 | 阶段 | 含义 | 报错行号 |
|---|---|---|---|
| a | 词法 | 非法符号（单 `&` 或竖线、未闭合字面量/注释等） | 符号所在行 |
| b | 语义 | 名字重定义 | 标识符行 |
| c | 语义 | 未定义名字 | 标识符行 |
| d | 语义 | 函数实参个数不匹配 | 函数名/调用行 |
| e | 语义 | 类型不匹配 | 相关表达式/标识符行 |
| f | 语义 | void 函数中出现带值的 return | `return` 行 |
| g | 语义 | 有返回值函数缺 return | 函数体结尾 `}` 行 |
| h | 语义 | 修改常量 | 左值行 |
| i | 语法 | 缺 `;` | 分号前一个记号行 |
| j | 语法 | 缺 `)`（及函数头部结构错误） | `)` 前一个记号行 |
| k | 语法 | 缺 `]` | `]` 前一个记号行 |
| l | 语义 | printf 格式符与表达式个数不匹配 | `printf` 行 |
| m | 语义 | 非循环块中的 break/continue | 关键字行 |
| n | 语义 | switch case 重复/多个 default | 重复的 case/default 行 |

## 附录 B：文法速查

```
CompUnit    → {Decl} {FuncDef} MainFuncDef
Decl        → ConstDecl | VarDecl
ConstDecl   → 'const' BType ConstDef { ',' ConstDef } ';'
BType       → 'int' | 'char'
ConstDef    → Ident [ '[' ConstExp ']' ] '=' ConstInitVal
ConstInitVal→ ConstExp | '{' [ ConstExp { ',' ConstExp } ] '}' | StringConst
VarDecl     → [ 'static' ] BType VarDef { ',' VarDef } ';'
VarDef      → Ident [ '[' ConstExp ']' ] [ '=' InitVal ]
InitVal     → Exp | '{' [ Exp { ',' Exp } ] '}' | StringConst
FuncDef     → FuncType Ident '(' [FuncFParams] ')' Block
MainFuncDef → 'int' 'main' '(' ')' Block
FuncType    → 'void' | 'int' | 'char'
FuncFParams → FuncFParam { ',' FuncFParam }
FuncFParam  → BType Ident [ '[' ']' ]
Block       → '{' { BlockItem } '}'
BlockItem   → Decl | Stmt
Stmt        → LVal '=' Exp ';'
            | [Exp] ';'
            | Block
            | 'if' '(' Cond ')' Stmt [ 'else' Stmt ]
            | 'while' '(' Cond ')' Stmt
            | 'switch' '(' Exp ')' '{' { CaseStmt } '}'
            | 'break' ';' | 'continue' ';'
            | 'return' [Exp] ';'
            | 'printf' '(' StringConst { ',' Exp } ')' ';'
CaseStmt    → 'case' Number ':' { Stmt } | 'default' ':' { Stmt }
Exp         → AddExp
Cond        → LOrExp
LVal        → Ident [ '[' Exp ']' ]
PrimaryExp  → '(' Exp ')' | LVal | Number
Number      → IntConst | CharConst
UnaryExp    → PrimaryExp | Ident '(' [FuncRParams] ')'
            | UnaryOp UnaryExp | '(' BType ')' UnaryExp
UnaryOp     → '+' | '-' | '!'
FuncRParams → Exp { ',' Exp }
MulExp      → UnaryExp | MulExp ('*' | '/' | '%') UnaryExp
AddExp      → MulExp | AddExp ('+' | '-') MulExp
RelExp      → AddExp | RelExp ('<' | '>' | '<=' | '>=') AddExp
EqExp       → RelExp | EqExp ('==' | '!=') RelExp
LAndExp     → EqExp | LAndExp '&&' EqExp
LOrExp      → LAndExp | LOrExp '||' LAndExp
ConstExp    → AddExp
```

## 附录 C：`symbol.txt` 类型名

| 声明 | 输出类型 |
|---|---|
| `int` 变量 | `Int` |
| `char` 变量 | `Char` |
| `const int` | `ConstInt` |
| `const char` | `ConstChar` |
| `static int` | `StaticInt` |
| `static char` | `StaticChar` |
| `int[]` | `IntArray` |
| `char[]` | `CharArray` |
| `const int[]` | `ConstIntArray` |
| `const char[]` | `ConstCharArray` |
| `static int[]` | `StaticIntArray` |
| `static char[]` | `StaticCharArray` |
| `int` 函数 | `IntFunc` |
| `char` 函数 | `CharFunc` |
| `void` 函数 | `VoidFunc` |

输出格式：`作用域编号 名字 类型`，按 `scopeId` 稳定排序，同作用域保持声明顺序。

## 附录 D：IR 指令速查

| 指令 | 操作数 | 结果 | 说明 |
|---|---|---|---|
| `add/sub/mul` | 同类型两个值 | 同类型 | 算术 |
| `sdiv/srem` | I32 | I32 | 有符号除/余 |
| `udiv/urem` | I8 | I8 | 无符号除/余（char） |
| `icmp` | 同类型两个值 | I32 0/1 | 比较 |
| `zext/trunc` | 值 | 目标类型 | 整型宽度转换 |
| `alloca` | 类型 | Ptr(T) | 仅 entry |
| `load` | Ptr(T) | T | 读内存 |
| `store` | Ptr(T), T | — | 写内存 |
| `gep` | 基址, 下标 | Ptr(T) | 数组元素地址 |
| `call` | 函数, 实参 | 返回类型 | 调用 |
| `phi` | 若干 (值, 前驱块) | 类型 | 汇合 |
| `copy` | 值 | 类型 | 复制/合并 |
| `br` | 目标块 | — | 无条件跳转 |
| `condbr` | 条件, 真/假块 | — | 条件跳转 |
| `ret` | 可选值 | — | 返回 |
| `unreachable` | — | — | 不可达 |

## 附录 E：LLVM 映射速查

| 源语言 | 内部 IR | LLVM IR |
|---|---|---|
| `int` | I32 | `i32` |
| `char` | I8 | `i8` |
| `int[]` / 数组形参 | Ptr(I32) | `i32*` |
| `char[]` / 数组形参 | Ptr(I8) | `i8*` |
| 一维数组对象 | Array(n, T) | `[n x T]` |
| `void` | Void | `void` |
| `a + b`（int） | `add I32` | `add i32` |
| `a / b`（char） | `udiv I8` | `udiv i8` |
| `a < b`（int） | `icmp slt` | `icmp slt` + `zext` |
| `a < b`（char） | `icmp ult` | `icmp ult` + `zext` |
| `(int)c` | `zext I8→I32` | `zext i8 to i32` |
| `(char)i` | `trunc I32→I8` | `trunc i32 to i8` |
| `a[i]`（全局/局部数组） | `gep` + `load` | `getelementptr [n x T], [n x T]* @g, i32 0, i32 %i` |
| `a[i]`（数组形参） | `gep` + `load` | `getelementptr T, T* %a, i32 %i` |
| 函数调用 | `call` | `call` |
| `printf("%d", x)` | 先求值，再 `call put_int` | `call void @put_int(i32 %x)` |
| `put_char` | `call` | `call void @put_char(i8 signext %c)` |
| 字符串字面量 | `ConstStr` | `@.str = private unnamed_addr constant [N x i8] c"..."` |

## 附录 F：术语

| 术语 | 含义 |
|---|---|
| AST | 抽象语法树，`ASTNode` 组成的树 |
| CFG | 控制流图，基本块 + 跳转边 |
| SSA | 静态单赋值，每个临时值只定义一次 |
| phi | SSA 汇合指令，按前驱选择值 |
| alloca | 栈上分配指令 |
| GEP | getelementptr，计算数组元素地址 |
| LICM | 循环不变量外提 |
| DCE | 死代码消除 |
| CSE | 公共子表达式消除 |
| Mem2Reg | 把内存变量提升为 SSA 值 |
| 消融开关 | `Diagnostics` 顶部用于诊断实验的编译期开关 |

## 附录 G：文件与类索引

| 文件 | 职责 | 状态 |
|---|---|---|
| `Compiler.java` | 驱动、I/O、阶段编排、`--opt` 等参数解析 | ✅ |
| `sysy/common/ErrorCode.java` | 错误码枚举（a–n 共 14 类） | ✅ |
| `sysy/common/CompileError.java` | 单条错误 | ✅ |
| `sysy/common/Diagnostics.java` | 错误收集/过滤/排序/消融 | ✅ |
| `sysy/common/TypeName.java` | 5 种取值类型 | ✅ |
| `sysy/lexer/Lexer.java` | 词法扫描 | ✅ |
| `sysy/lexer/Token.java` | 记号 | ✅ |
| `sysy/lexer/TokenType.java` | 终结符常量 | ✅ |
| `sysy/lexer/KeywordTable.java` | 关键字表 | ✅ |
| `sysy/lexer/OperatorTable.java` | 运算符/界符表 | ✅ |
| `sysy/parser/Parser.java` | 递归下降 + 错误恢复（745 行） | ✅ |
| `sysy/parser/ASTNode.java` | 通用 AST 节点 | ✅ |
| `sysy/parser/AstType.java` | 节点类型/形态常量（509 行） | ✅ |
| `sysy/semantic/SemanticAnalyzer.java` | 符号表 + 语义检查（814 行） | ✅ |
| `sysy/semantic/Symbol.java` | 符号条目 | ✅ |
| `sysy/semantic/SymbolTable.java` | 分层符号表 | ✅ |
| `sysy/ir/`（16 个类） | IR 模型、`IrBuilder`（955 行）、`ConstEvaluator`（253 行）、`IrVerifier`（198 行） | ✅ |
| `sysy/opt/`（3 个类） | `IrPass` 接口、`Optimizer` 调度、`ConstantFoldingPass` | ✅ |
| `sysy/codegen/`（2 个类） | `LlvmEmitter`（214 行）、`MipsEmitter`（423 行） | ✅ |
| `submit/` | `make_submission.py` 生成的拍平提交目录 | ✅ |
| `tools/make_submission.py` | 拍平提交目录 | ✅ |
| `tools/mutation_sweep.py` | 错误恢复扫描 | ✅ |
| `tools/run_codegen_tests.py` | 代码生成回归（81 例：LLVM 校验 + MARS + 期望输出） | ✅ |
| `tools/run_llvm_jit_tests.py` | LLVM IR JIT 语义回归（18 例） | ✅ |
| `config.json` / `testfile.txt` | 平台配置（Java + MIPS）/ 当前输入 | ✅ |
| `README.md` | 运行、参数、模块与仓库说明 | ✅ |
| `DESIGN.md` | 本文档：完整设计基线与 ADR | ✅ |
| `GUIDE.md` | 项目导读与新增文法操作指南 | ✅ |
| `AST_TO_IR.md` | AST → IR 降低的逐段实现说明 | ✅ |
| `CODEGEN_ARCHITECTURE.md` | 中端与双后端的实现架构 | ✅ |

> `tools/mars/Mars4_5.jar` 为第三方模拟器，未纳入仓库；运行代码生成回归前需自行下载放入该目录（见 `README.md`）。

---

## 附录 H：需求追踪矩阵（摘要）

| 需求 | 设计位置 | 实现位置 | 测试 |
|---|---|---|---|
| 词法 a 类错误 | 4.6 | `Lexer` | mutation sweep / 词法用例 |
| 语法 i/j/k | 5.3–5.5 | `Parser` | mutation sweep |
| 语义 b–h、l–n | 6.5–6.9 | `SemanticAnalyzer` | 语义用例 |
| 符号表输出 | 3.5、附录 C | `SymbolTable` / `Symbol` | symbol 用例 |
| 短路求值 | 7.5.3 | `IrBuilder.genCond` | 短路用例 |
| 数组/字符串初始化 | 7.6.1、7.7 | `IrBuilder` | 数组用例 |
| switch 贯穿 | 7.6.5 | `IrBuilder` | switch 用例 |
| static 局部 | 7.6.1、7.7 | `IrBuilder` | static 用例 |
| printf 先求值后输出 | 7.6.8 | `IrBuilder` | printf 用例 |
| LLVM 输出 | 9 | `LlvmEmitter` | `llvm-as` + 执行测试 |
| MIPS 输出 | 9 | `MipsEmitter` | MARS 运行 + 期望输出比对 |
| IR 结构自校验 | 7 | `IrVerifier` | `run_codegen_tests.py` 全例前置校验 |
| 输出确定性 | 0、3 | `Diagnostics` / `IrBuilder` | 同输入多次运行逐字节比对 |
| 优化正确性 | 8 | `sysy/opt` | `-O0/-O1` 差分（`--opt-diff`） |
| 打包/Java 8 | 10.4–10.5 | `Compiler` / `make_submission.py` | 提交检查清单 |
