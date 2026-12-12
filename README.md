# SysY 编译器

从 SysY 源码（C 的子集）一路编译到 **MIPS 汇编**与 **LLVM IR** 的教学级编译器，Java 实现，约 6,000 行 / 37 个源文件。

词法分析 → 递归下降语法分析 → 语义检查 → LLVM 风格内存 IR → 常量折叠 → 双目标代码生成，全流程跑通并通过课程平台评测。

**为什么值得看**

- **双后端**：同一份内存 IR 降低出两种目标（LLVM IR 文本 + MIPS 汇编），验证 IR 层的目标无关性
- **IR 自校验**：`IrVerifier` 在代码生成前检查类型与控制流，把错误挡在下游之前
- **可插拔优化**：`IrPass` 接口 + `Optimizer` 调度，每个 pass 可单独关闭，保证 `-O0` 与优化后输出一致
- **确定性输出**：不依赖哈希迭代顺序、编号按固定顺序分配，同输入逐字节一致，回归测试可精确 diff
- **诊断策略对齐计分规则**：按"报对首错 60%、多报每个扣 10%"设计错误恢复，优先不误报

## 快速开始

```bash
javac -encoding UTF-8 Compiler.java $(find sysy -name "*.java")
java Compiler -v            # 读取工作目录下的 testfile.txt
```

输出：`error.txt`（有错时）、`symbol.txt`、`llvm_ir.txt`、`mips.txt`。MIPS 由 MARS 4.5 执行（需自行下载放入 `tools/mars/`）。

## 仓库说明

| 目录 | 内容 |
|---|---|
| `sysy/` | **主源码**，按包组织（`lexer` / `parser` / `semantic` / `ir` / `opt` / `codegen`） |
| `submit/` | 提交给评测平台的**拍平版**：包名去掉，所有类同处默认包，由 `tools/make_submission.py` 生成 |
| `Compiler.java` | 主类，无包声明（平台要求主类在最外层） |
| `tools/` | 回归脚本：变异扫描、代码生成测试、LLVM JIT 语义测试 |
| `DESIGN.md` | 完整设计文档（含 ADR 决策记录） |
| `GUIDE.md` | 项目导读 + 如何新增一条文法 |

> `tools/mars/` 中的 MARS 模拟器为第三方工具，未纳入本仓库，运行代码生成测试前请自行下载 `Mars4_5.jar` 放入该目录。

---

# SysY 编译器（2026 编译技术实验）

源语言是 SysY（C 的子集）。程序读入工作目录下的 `testfile.txt`，做词法 / 语法 / 语义分析，
无错误时继续生成中间代码和目标代码：

- 检查出错误 → 写 `error.txt`，每行 `行号 类别码`（类别码见文法说明"错误处理"一节，a ~ n），
  不再进行代码生成；
- 没有错误 → 写 `symbol.txt`、`llvm_ir.txt`（LLVM IR 中间代码）和 `mips.txt`（MIPS 汇编）。

`config.json` 中 `objectCode = MIPS`；中间代码选择 LLVM IR，MIPS 由同一份内存 IR 降低得到
（不是回头解析文本）。

整体设计、阶段契约与代码生成方案见 [DESIGN.md](DESIGN.md)。
第一次读代码、或者准备新增文法，建议先看 [GUIDE.md](GUIDE.md)（项目导读与新增文法操作指南）。

## 目录结构

```
on/                           工程根即源码根
├── Compiler.java             主类（第一层、默认包）：读文件 → 三个阶段 → 输出
├── sysy/                     其余代码按包分目录
│   ├── common/               三个阶段共用的东西
│   │   ├── ErrorCode.java    错误类别码 a~n 的枚举（新增错误码的位置）
│   │   ├── CompileError.java 一条错误（行号 + 类别码）
│   │   ├── Diagnostics.java  错误收集、消融开关、"每行至多一条"策略、排序输出
│   │   └── TypeName.java     取值类型常量 int/char/int[]/char[]/void
│   ├── lexer/                词法分析
│   │   ├── Lexer.java        扫描器（注释、常量、记号）
│   │   ├── Token.java        记号（类型 + 原文 + 行号）
│   │   ├── TokenType.java    终结符常量
│   │   ├── KeywordTable.java 关键字表（新增关键字的位置）
│   │   └── OperatorTable.java运算符/界符表（新增运算符的位置）
│   ├── parser/               语法分析
│   │   ├── Parser.java       递归下降，一个方法对应一条产生式
│   │   ├── ASTNode.java      语法树节点（含 opTokens / symbol 标注）
│   │   └── AstType.java      节点类型与语句/初值形态常量（新增文法节点的位置）
│   ├── semantic/             语义分析
│   │   ├── SemanticAnalyzer.java 符号表登记 + 语义检查 + AST 标注
│   │   ├── Symbol.java       符号表条目（结构化类型信息 + 常量值/数组长度）
│   │   └── SymbolTable.java  分层作用域符号表
│   ├── ir/                   中间代码（LLVM 风格的内存 IR）
│   │   ├── IrType / IrValue / IrInstruction / IrBasicBlock / IrFunction / IrModule
│   │   ├── IrBuilder.java    AST → IR（表达式、短路、switch、printf 展开）
│   │   ├── ConstEvaluator.java 常量表达式求值
│   │   └── IrVerifier.java   类型/控制流自检
│   ├── opt/                  优化框架
│   │   ├── IrPass.java       统一 pass 接口
│   │   ├── Optimizer.java    按 -O 级别组装 pass
│   │   └── ConstantFoldingPass.java 局部常量折叠
│   └── codegen/              目标代码生成
│       ├── LlvmEmitter.java  内存 IR → llvm_ir.txt（类型化指针）
│       └── MipsEmitter.java  内存 IR → mips.txt（MARS 系统调用）
├── testfile.txt              运行输入（样例）
├── config.json               平台配置（语言 / 目标代码 = MIPS），提交时要带上
├── DESIGN.md                 整体设计文档
├── GUIDE.md                  项目导读与新增文法操作指南
├── tools/
│   ├── make_submission.py    生成平台要求的"一层目录"提交目录 submit/
│   ├── mutation_sweep.py     错误恢复回归扫描（改完文法跑一遍）
│   ├── run_codegen_tests.py  代码生成回归（LLVM 校验 + MARS 运行）
│   ├── run_llvm_jit_tests.py LLVM IR 语义回归（llvmlite JIT，可选）
│   ├── codegen_tests/        带期望输出的代码生成用例
│   ├── jit_tests/            无 I/O、直接返回结果的 LLVM 语义用例
│   ├── mars/Mars4_5.jar      MARS 模拟器（本地测试用，不进入提交）
│   └── samples/*.sy          扫描用的正确样例程序
├── submit/                   由 make_submission.py 生成（已从 IDEA 索引中排除）
└── on.iml / .idea/           IDEA 工程与运行配置
```

主类 `Compiler` 没有包声明（平台要求主类在最外层），`sysy/` 下的类各按包组织；
`tools/make_submission.py` 拍平时会把 `sysy/` 的包名一并去掉，使所有类同处默认包。

## 怎么运行

**IDEA**：直接 `Open` 本目录，运行配置 **Compiler (testfile.txt)** 已经配好：
主类 `Compiler`，工作目录是工程根目录（这样 `testfile.txt` 能被找到），参数 `-v` 会把写出的结果同时打印到控制台。

- 如果 IDEA 提示找不到 SDK：`File → Project Structure → Project SDK` 选本机 JDK 1.8 即可（`misc.xml` 里预填的名字是 `1.8`）。
- 想临时换输入文件：在运行配置的 Program arguments 里改成 `-v --input 路径`。

**命令行**：

```bash
javac -encoding UTF-8 -d out -sourcepath . Compiler.java
cd 某个放有 testfile.txt 的目录
java -cp <out目录> Compiler -v
```

命令行参数都可省略（平台评测不传参数）：

- `--input/-i <文件>` 指定输入（默认 `testfile.txt`）；
- `--verbose/-v` 打印写出的文件摘要；
- `--opt` / `-O1` / `-O2` 开启优化（当前为局部常量折叠），`-O0` 关闭（默认）。

## 代码生成

无错误的程序会依次经过：

```
AST → IrBuilder → IrModule → Optimizer（可关闭）→ IrVerifier
                                              ├→ LlvmEmitter → llvm_ir.txt
                                              └→ MipsEmitter → mips.txt
```

- **中间代码**选择 LLVM IR：`sysy/ir` 里是一套带类型、基本块和 GEP 的内存 IR，可输出为
  `llvm_ir.txt`；按 `LLVM题目说明.txt` 使用类型化指针（`i8*` / `i32*`），运行时库只做声明。
- **MIPS** 由同一份内存 IR 直接降低（不回头解析 LLVM 文本）：`sysy/codegen/MipsEmitter.java`。
  所有值保守地放在栈帧里，函数调用遵循自己的栈约定，I/O 用 MARS 系统调用
  （5/12/8/1/11/4），不链接 libsysy。
- **优化接口**：`sysy/opt/IrPass.java` 是统一的 pass 接口，`Optimizer` 按 `-O` 级别组装；
  默认 `-O0` 保证与前端语义完全一致，所有优化输出都必须通过 `run_codegen_tests.py --opt-diff`。
- **错误程序**不做代码生成；中端若自检失败（内部 bug），只在 stderr 报错，不写出半成品目标文件。

本地验证 MIPS（需要 MARS）：

```bash
java -jar tools/mars/Mars4_5.jar nc mips.txt < input.txt
```

## 回归测试

```bash
python tools/mutation_sweep.py             # 前端错误恢复（改文法后必跑）
python tools/run_codegen_tests.py          # 81 个代码生成用例：LLVM 校验 + MARS 运行
python tools/run_codegen_tests.py --opt-diff  # 额外要求 O0/O1 输出一致
python tools/run_llvm_jit_tests.py         # LLVM IR 语义（可选，需要 pip install llvmlite）
```

`run_codegen_tests.py` 需要 `tools/mars/Mars4_5.jar`；仓库里已经放了一份用于本地测试，
它不会进入 `submit/`，平台提交也不需要它。

## 怎么提交

平台收的是一层目录里的所有 `.java`（默认包，没有 `package` 声明，见原来的 `Compiler.zip`），
所以本地虽然分了包，提交前用工具拍平：

```bash
python tools/make_submission.py          # 生成 submit/，并自动编译 + 跑样例验证
python tools/make_submission.py --zip    # 额外生成 Compiler_submit.zip
```

`submit/` 里就是可直接上传的文件（`.java` 去掉包名后平铺 + `config.json` + 样例 `testfile.txt`）。
**改动代码后记得重新跑一次这个脚本**——工程里 `sysy/` 是分包的，直接传工程目录平台编译不过，要传 `submit/` 里的平铺版本。

## 错误处理的两条约定

文档保证"**每一行中最多只有一个错误**"，而评测是"多报/错报每个扣 10%"，所以：

1. **解析出错后不能连锁**。`expect` 失败时只报错、不消费记号；可选成分（`[FuncFParams]`、
   `[FuncRParams]`、`return` 的 `[Exp]`）先判断首记号能否开启它，不能开启就不解析
   （否则会把后面的 `}` 当表达式吃掉，一次错误变成几十条）。改动恢复逻辑后请跑
   `tools/mutation_sweep.py` 验证。
2. **同一行只留一条**。语义分析同一行只保留最先发现的一条（`Diagnostics.addSemantic`）；
   已经有词法/语法错误的行不再报语义错误（`Diagnostics.NO_SEMA_ON_SYNTAX_LINE`）。

诊断消融开关集中在 `Diagnostics` 顶部（`REPORT_LEXER/PARSER/SEMA`、`BLOCK_SEMA_CODES`、
`ONLY_FIRST_ERROR`、`NO_SEMA_ON_SYNTAX_LINE`），正式提交保持默认值，调试时可逐项开关反推
平台期望输出里包含哪类错误。

## 新增一条文法要改哪里

以"增加 `do { } while(cond);` 语句"为例，按下面顺序改（每一步都有对应的扩展点）：

1. **终结符**：`TokenType` 加 `DOTK`；`KeywordTable` 加 `KEYWORDS.put("do", TokenType.DOTK);`
   （若是运算符则改 `OperatorTable`）。词法器不用动。
2. **节点类型**：`AstType` 加节点常量（若新语句有形态区分，再加到 `StmtKind`）。
3. **语法**：在 `Parser` 里对照相邻产生式写 `parseDoStmt()`（或在 `parseStmt` 的 if-else 链里加分支），
   挂到父产生式上；注意可选成分用 `expect` + `canStartExp()` 的写法，保持错误恢复不连锁。
4. **语义**：需要检查就在 `SemanticAnalyzer.analyzeStmt` 加分支（按 `stmt.kind` 分派）；
   要引入新类型则改 `TypeName` 与 `Symbol`。**不需要检查就跳过这一步**。
5. **错误码**：新的错误类别在 `ErrorCode` 加枚举。
6. **验证**：`tools/mutation_sweep.py` 扫一遍样例，确认错误恢复没被破坏；
   再加一个覆盖新文法的正确样例（放 `tools/samples/`）。

## 已知取舍（有意为之，不是 bug）

- **g 类错误只看函数体最后一条语句是不是 `return`**，不做控制流分析（文法说明：
  "只需要考虑函数末尾是否存在 return 语句"）。因此
  `int f(){ if(x){return 1;} else {return 2;} }` 会报 g；而文档保证测试程序里
  有返回值的函数末尾一定显式给出 `return`，所以这样判不会误报真实用例。
- **删掉一个 `;` 可能无法察觉**：若下一行恰好以 `;` 开头（那个分号会被当作本条语句的分号消费），
  或删掉的是整行空语句，程序仍然合法，任何编译器都判不出来——`mutation_sweep.py` 会跳过这两类。
- **关系/相等表达式的类型**：文法里 `Exp → AddExp`，关系与逻辑运算只能出现在 `Cond` 里，
  不会参与赋值/传参的类型检查，所以 `RelExp/EqExp` 的结果类型取操作数类型即可。
- **MIPS 目前不做寄存器分配**：每个临时值/局部变量一个栈槽，正确性优先，代码体积偏大；
  这是为后续"竞速排序"预留的优化入口（`sysy/opt` 的 pass 框架、MipsEmitter 的槽位分配可替换）。
- **LLVM IR 用类型化指针**（`i8*` / `i32*`）而不是新版 opaque `ptr`，以匹配评测机在
  `LLVM题目说明.txt` 中给出的运行时库声明；本地 llvmlite（LLVM 20）会做自动升级，所以
  额外用 `IrVerifier` 检查内部类型一致，避免"新版能过、旧版报错"。
- **`switch` 保留 C 风格贯穿**；`printf` 先求值全部实参，再按格式串展开成 `put_*` 调用。

## 备份与历史

重构（改成分包结构）之前的平铺源码备份在原始 `on/` 工程的 `submit/` 目录里
（`Compiler.zip` 等即从前提交给平台的包）；当前 `on - 副本/submit/` 已由
`tools/make_submission.py` 按最新源码重新生成。
