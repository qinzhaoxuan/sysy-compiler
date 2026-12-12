# SysY 编译器：代码生成部分的实现架构

> **范围说明**
>
> 本文的起点是一个已经完成**词法分析、语法分析、语义分析**的编译器前端：它只输出
> `error.txt` / `symbol.txt`，`Compiler.java` 里当时只留了一个"后续阶段"的占位注释。
> 本文说明**代码生成这一部分**是怎么从那个状态长出来的，不重复前端的词法/语法/语义设计。
>
> 路线选择依据课程任务书（未纳入仓库）：在 PCODE / LLVM IR / MIPS 中选择目标代码形式，
> 并先生成中间代码。最终选定 **LLVM IR 作中间代码，再由同一份中间代码生成 MIPS**，
> `config.json` 的 `objectCode` 为 `MIPS`。
>
> 本文以仓库中的实际代码为准（`sysy/ir/`、`sysy/opt/`、`sysy/codegen/`、`Compiler.java`），
> 不是设计稿；`DESIGN.md` 是面向全流程的设计文档，两者细节不一致时以源码为准。

---

## 0. 一页纸总览

### 0.1 做了什么

在原有前端之后，新增了一条完整的"中端 + 后端"链路：

```
带语义标注的 AST
      │
      ▼
  IrBuilder ──────────────► IrModule（自定义内存 IR）
      │                         │
      │                         ├─ Optimizer（可关，默认 O0）
      │                         ├─ IrVerifier（自检）
      │                         │
      │                         ├─ LlvmEmitter ──► llvm_ir.txt
      │                         └─ MipsEmitter ──► mips.txt
      │
      └─ 常量求值：ConstEvaluator（数组长度、全局初值、case 值）
```

关键点：**只有一份中间表示**。LLVM 文本和 MIPS 汇编都由内存中的 `IrModule`
生成；MIPS 后端不回头解析 `llvm_ir.txt`。

### 0.2 改动面

| 类别 | 内容 | 说明 |
|---|---|---|
| 新增包 | `sysy/ir/`（16 个类） | IR 模型、构建器、常量求值、自检 |
| 新增包 | `sysy/opt/`（3 个类） | pass 接口、优化驱动、常量折叠 |
| 新增包 | `sysy/codegen/`（2 个类） | LLVM emitter、MIPS emitter |
| 前端适配 | `ASTNode`、`Parser`、`Symbol`、`SemanticAnalyzer` | **只加标注**，不改变任何诊断行为 |
| 驱动 | `Compiler.java` | 接入中端/后端、`--opt` 参数、输出两个目标文件 |
| 配置 | `config.json` | `objectCode: LLVM → MIPS` |
| 测试 | `tools/codegen_tests/`（81 例）、`tools/jit_tests/`（18 例）、`run_codegen_tests.py`、`run_llvm_jit_tests.py` | 端到端验证代码生成（MARS 需自行下载到 `tools/mars/`） |
| 文档/提交 | `README.md`、`DESIGN.md`、`tools/make_submission.py` 的产物 | 提交目录仍是平台要求的默认包平铺结构 |

新增 Java 文件共 21 个；前端只改动了 4 个类加驱动，且改动全部是"记录语义阶段已经知道的信息"。

### 0.3 实现方法一句话

**先把前端产物中代码生成需要的信息补齐并固化成契约，再定义与目标无关的 IR；
然后按"IR 模型 → 构建器 → 自检 → LLVM 后端 → MIPS 后端 → 优化框架 → 驱动与测试"
的顺序逐层落地，每一层都可以单独验证。**

---

## 1. 起点、目标与边界

### 1.1 起点

开工前的 `sysy/` 只有前端四个包：

```
common/   CompileError、Diagnostics、ErrorCode
lexer/    Lexer、Token、TokenType、KeywordTable、OperatorTable
parser/   Parser、ASTNode、AstType
semantic/ SemanticAnalyzer、Symbol、SymbolTable
```

`Compiler.main` 当时在语义分析后直接输出 `symbol.txt`，后续阶段只有一段占位注释：

```java
// ==================== 后续阶段接口 ====================
// 中间代码生成 / 目标代码生成在这里接入，例如：
//     if (!diagnostics.hasErrors()) {
//         new CodeGenerator(compUnit, sema.getSymtab()).generate();
//     }
```

### 1.2 任务与约束

来自两份要求文档的硬约束：

1. **中间代码**：选择 LLVM IR，输出 `llvm_ir.txt`；必须符合 LLVM IR 语法，
   I/O 使用课程运行时库的 6 个函数并**显式声明**；按 `LLVM题目说明.txt` 使用
   **类型化指针**（`i8*` / `i32*`），不能使用新版 opaque `ptr`。
2. **目标代码**：选择 MIPS，输出 `mips.txt`；**不能调用 libsysy**，I/O 必须用
   MARS 系统调用自行实现；需要预留优化接口与开关（后续参加竞速排序）。
3. **平台形态**：提交时所有 `.java` 平铺在默认包；Java 8；输出 UTF-8 无 BOM；
   评测不传命令行参数。
4. **前端行为不变**：有错误时仍然只写 `error.txt`，每行"行号 类别码"；
   无错误时仍写 `symbol.txt`，并新增两个目标文件。错误程序不做代码生成。

### 1.3 边界

- 代码生成阶段**不重新做语义检查**：只接受语义阶段无错误的 AST。
- 前端只补充代码生成所需的标注（运算符、符号引用、常量值/数组长度），
  **不改变 `error.txt` / `symbol.txt` 的内容和顺序**。
- 后端只认识 IR，不认识 Token / AST / Symbol；新增后端不需要理解前端。
- 明确不做的事：不实现寄存器分配和指令调度（MIPS 所有值落栈帧）；
  优化只实现常量折叠，其余 pass 只留接口；不改变前端任何诊断行为。

---

## 2. 为代码生成对前端做的适配

这一步的设计原则是：**前端已经知道的东西，不要让中端再猜一遍；但也不要让中端
重新实现一遍前端。**

### 2.1 `ASTNode`：补两个标注字段

| 字段 | 原因 |
|---|---|
| `List<Token> opTokens` | 原来的 AST 对 `a + b - c` 只保留操作数 `[a,b,c]`，运算符被丢弃；IR 生成必须知道每个运算符是 `+` 还是 `-`、`*` 还是 `%` |
| `Symbol symbol` | LVal、函数调用、声明、形参在语义阶段已经解析到符号；IR 直接取类型、存储类别、常量值，不重建作用域 |

### 2.2 `Parser`：记录运算符

在 6 个"链式表达式"解析方法（`MulExp`、`AddExp`、`RelExp`、`EqExp`、`LAndExp`、`LOrExp`）里，
把原来丢弃的 `next()` 改成 `node.opTokens.add(next())`。
`opTokens` 长度恒为 `children.size() - 1`，与操作数一一对应，IR 构建器据此还原
左结合的运算链。

### 2.3 `Symbol`：补代码生成需要的字段

```java
public boolean isGlobal;      // 全局声明
public boolean isParam;       // 函数形参
public int arrayLength = -1;  // 数组长度（元素个数）
public Integer constValue;    // 标量常量的值（char 归一化到 0..255）
public int[] constArray;      // 常量数组的元素值
```

### 2.4 `SemanticAnalyzer`：在已有遍历中顺手填写

只在语义分析**已经完成**的节点上挂引用/填值，不新增任何检查和报错：

- 变量/常量声明：`def.symbol = s`、`s.isGlobal = global`；
- 函数定义：`node.symbol = funcSym`；
- 形参：`p.symbol = ps`、`ps.isParam = true`、`ps.isGlobal = false`；
- 左值：`lval.symbol = s`；
- 用户函数调用：`node.symbol = s`（运行时库调用不挂符号，IR 按名字识别）。

### 2.5 为什么要这样做

- 中端不需要再维护一份符号表，也不需要重新做名字解析；
- 前端诊断代码几乎零改动，`tools/mutation_sweep.py` 仍可用来确认错误恢复未被破坏；
- 标注是"单向增加"的：即使某个标注没被用到，也不影响前端原有输出。

---

## 3. 总体架构：一份 IR，两个后端

### 3.1 分层与依赖方向

```
                    Compiler.java（驱动）
        ┌───────────────┬───────────────┬──────────────┐
        ▼               ▼               ▼              ▼
   sysy.lexer     sysy.parser     sysy.semantic   sysy.opt / sysy.codegen
        └───────────────┴───────────────┘              │
                        ▼                              │
             sysy.ir（IrBuilder / ConstEvaluator）      │
                        │                              │
                        ▼                              ▼
        ┌─────────────────────────────────────────────────────┐
        │  sysy.ir 的模型部分                                  │
        │  IrType / IrValue / IrInstruction / IrBasicBlock /   │
        │  IrFunction / IrModule / IrVerifier                 │
        └─────────────────────────────────────────────────────┘
```

依赖规则：

- **IR 模型**（类型、值、指令、容器、Verifier）不 import 任何前端类，只依赖 `java.util`；
- **IR 构建器**（`IrBuilder`、`ConstEvaluator`）是前端到 IR 的适配层，允许 import
  `sysy.parser` / `sysy.semantic` / `sysy.lexer`；
- **优化**只 import `sysy.ir`；
- **两个 emitter** 只 import `sysy.ir`；
- 因此后端与优化对前端完全无知，新增目标只需实现 `emit(IrModule)`。

### 3.2 阶段契约

| 边界 | 输入 | 输出 | 约定 |
|---|---|---|---|
| 前端 → IR | 无错误的标注 AST | `IrModule` | `Symbol` 已带常量值/数组长度；`opTokens` 完整；`kind`/`declType`/`formatStr` 已填 |
| IR → 优化 | `IrModule` | 原地修改的 `IrModule` | pass 必须保持 IR 不变量 |
| IR → 后端 | 通过 `IrVerifier` 的 `IrModule` | 文本 | 后端只读，不修改 IR |
| 驱动 → 文件 | 两段文本 | `llvm_ir.txt` / `mips.txt` | 有错误时一律不写目标文件 |

### 3.3 实现顺序（实际落地方式）

1. **读要求与前端**：确认 `Compiler.java` 中留给后续阶段的接入点、语义阶段的 `Symbol` 能提供什么。
2. **补前端标注**：`opTokens`、`symbol`、常量值/数组长度字段；先保证前端回归不变。
3. **定义 IR 模型**：类型、值、指令、基本块、函数、模块；此时还没有任何转换逻辑。
4. **实现 `IrBuilder`**：按语句/表达式逐类翻译；先打通最小程序，再补特殊构造
   （短路、`switch` 贯穿、`printf` 展开、数组/形参、`static`）。
5. **实现 `LlvmEmitter`**：作为 IR 的第一个消费者，用 llvmlite 校验生成文本，
   先让 hello world 通过，再扩特性。
6. **实现 `MipsEmitter`**：先做栈帧分配 `Frame`，再逐指令降低；用 MARS 运行样例对拍。
7. **补 `IrVerifier` 与优化框架**：把不变量变成可执行检查；实现 `IrPass` 与常量折叠，
   默认 `-O0`。
8. **驱动与测试**：接入 `Compiler.main`，生成 81 个端到端用例、18 个 JIT 用例，
   做 O0/O1 差分、随机程序差分、提交目录验证。

这个顺序的核心是：**每层先有可验证的产物，再往上叠**。LLVM 后端先实现，是因为它
能最快暴露 IR 设计中的类型/控制流问题；MIPS 后端复用已经被验证过的 IR。

---

## 4. 中间表示（IR）设计

### 4.1 设计目标

IR 需要同时满足四件事：

1. **目标无关**：LLVM 和 MIPS 都能从中降低；
2. **带类型**：指针、数组、int/char 的类型信息不能丢，便于自检；
3. **有显式控制流**：基本块 + 终结指令，短路和循环直接映射；
4. **可序列化**：能一对一映射到 LLVM IR 文本，便于人工阅读和测试。

### 4.2 类型系统 `IrType`

```java
Kind = I32 | I8 | PTR | ARRAY | VOID
```

| 类型 | 含义 | LLVM 写法 |
|---|---|---|
| `I32` | SysY `int` | `i32` |
| `I8` | SysY `char`（无符号 8 位，值归一化 0..255） | `i8` |
| `PTR(T)` | 指向 T 的地址（数组形参、元素地址、字符串） | `T*`（类型化指针） |
| `ARRAY(n, T)` | 长度为 n 的数组对象 | `[n x T]` |
| `VOID` | 仅函数返回类型 | `void` |

要点：

- `IrType` 是**值对象**：结构相同即 `equals`，可直接作为 Map 键；
- 指针显式保留元素类型，GEP / load / store / 调用检查都能做；
- 没有函数类型：调用指令直接持有 `IrFunction` 引用（用户函数）或运行时函数名；
- 没有把数组退化为裸指针：`IrLocal` / `IrGlobal` 的 `PTR(ARRAY)` 与数组形参的
  `PTR(T)` 在类型上可区分，GEP 的两套写法由类型决定，而不是靠上下文猜。

### 4.3 值模型 `IrValue`

```
IrValue（抽象，字段 type: IrType，方法 llvmOperand()）
├── IrConst   字面量；char 值始终归一化到 0..255
├── IrTemp    指令结果；函数内编号 %t0, %t1, ...
├── IrParam   形参入口值；带 index
├── IrLocal   alloca 的结果；类型是 PTR(allocType)
├── IrGlobal  全局/静态局部地址；类型是 PTR(allocType)
└── IrString  字符串常量地址；类型是 PTR(ARRAY(N+1, i8))，bytes 含结尾 0
```

"值"与"地址"在类型上统一：`IrLocal` / `IrGlobal` / `IrString` 本身就是地址值，
`IrTemp` 既可能是算术结果，也可能是 GEP 算出的地址，类型字段决定用法。

### 4.4 指令模型 `IrInstruction` 与 `IrOp`

没有为每条指令建一个类，而是**一个通用指令类 + 按操作码使用不同字段**，
用静态工厂方法约束构造方式：

| `IrOp` | 含义 | 主要字段 | 结果 |
|---|---|---|---|
| `ALLOCA` | 栈上分配 | `result`(IrLocal), `allocType` | 局部地址 |
| `LOAD` | 取数 | `a`(地址), `type` | `IrTemp` |
| `STORE` | 存数 | `a`(值), `b`(地址), `type` | 无 |
| `GEP` | 元素地址 | `a`(基址), `b`(下标) | `IrTemp` |
| `BIN` | 算术 | `pred`(add/sub/mul/sdiv/srem/udiv/urem), `a`, `b` | `IrTemp` |
| `ICMP` | 比较 | `pred`(eq/ne/slt/.../uge), `a`, `b` | `IrTemp`（i32 0/1） |
| `ZEXT` | i8 → i32 | `a` | `IrTemp` |
| `TRUNC` | i32 → i8 | `a` | `IrTemp` |
| `CALL` | 调用 | `callee` 或 `runtime`, `args`, `type` | 可有可无 |
| `BR` | 无条件跳转 | `target` | 无 |
| `COND_BR` | 条件跳转 | `a`(条件), `targetTrue`, `targetFalse` | 无 |
| `RET` | 返回 | `a`, `type` | 无 |
| `UNREACHABLE` | 不可达 | 无 | 无 |

设计取舍：

- 优点：文件少、新增 op 的成本低、所有指令共用 `isTerminator()` 和
  `replaceOperand()`；
- 代价：字段是"并集"，单看一条指令不能从类型上区分哪些字段有效；
  因此配套 `IrVerifier` 按 op 检查字段和类型，静态工厂统一初始化；
- `line` 字段保留给调试定位，当前构建器未逐条填充。

### 4.5 容器与命名

| 容器 | 内容 | 命名规则 |
|---|---|---|
| `IrModule` | 全局对象、字符串池、函数 | 全局 `@name`；字符串 `@.str0`, `@.str1`, ...（按内容去重） |
| `IrFunction` | 形参、基本块、entry | 临时值 `%t0..`；标签 `L0..`；形参/局部 `name.scopeId` |
| `IrBasicBlock` | 指令列表 | `entry` 固定为函数入口 |
| `IrInstruction` | 见上 | — |

补充规则：

- `IrModule.internString(byte[])` 自动补结尾 `0`，按字节内容去重；
- `IrFunction.uniqueName(base)` 保证 alloca / 形参的局部名在函数内唯一
  （冲突时追加 `.1`、`.2`）；
- `static` 局部变量提升为模块级 `IrGlobal`，名字用 `.static.<函数>.<变量>.<序号>`，
  利用源码标识符不允许 `.` 这一点避免与用户全局名冲突；
- 所有计数器都是函数/模块内的确定性编号，同样输入必得同样文本。

### 4.6 IR 不变量

由 `IrVerifier` 在代码生成后、输出前检查（详见第 6 节）：

1. 每个基本块非空，最后一条必须是终结指令，且终结指令不能出现在中间；
2. `alloca` 只能出现在函数的 `entry` 块；
3. `br` / `condbr` 的目标必须是本函数内存在的基本块；
4. `load` / `store` / `gep` 的地址元素类型与指令类型一致；
5. `BIN` 两操作数与结果类型一致；`ICMP` 谓词与操作数类型匹配
   （`i8` 用无符号谓词，`i32` 用有符号谓词）；
6. `CALL` 的实参个数/类型与用户函数签名一致；运行时调用必须是 6 个库函数之一，
   且签名完全匹配；
7. `RET` 的类型与函数返回类型一致，`void` 返回不得带值。

### 4.7 为什么不用 SSA + phi

这是整个 IR 最重要的取舍：

- 局部变量、数组、形参一律 `alloca` 到栈槽，用 `load/store` 访问；
- 表达式结果仍然用新的临时值，但**不强制 SSA**，也不生成 `phi`；
- 短路 `&&` / `||` 的"值形式"通过一个结果槽 + 基本块写入 0/1，天然避开 phi。

原因：

1. 后端（尤其 MIPS）可以直接按"每个值一个栈槽"实现，正确性容易保证；
2. `switch` 贯穿、`break/continue`、`printf` 展开等控制流构造不需要维护 phi 参数；
3. 后续要优化时，`mem2reg` 可以作为独立 pass 把非取址标量提升为 SSA，
   架构上留好了入口，而不是一开始就把复杂度压给所有 pass 和所有后端。

代价是 O0 代码较冗长（大量 load/store），这在"正确性优先、优化留到竞速排序"的
课程要求下是可接受的。

---

## 5. `IrBuilder`：AST → IR

`IrBuilder` 是代码生成的核心，955 行，放在 `sysy/ir/IrBuilder.java`。

### 5.1 前置契约与状态

- 构造参数只有 `ASTNode compUnit`（不需要再传符号表，标注已经挂在 AST 上）；
- `build()` 按源码顺序遍历顶层声明/函数，产出 `IrModule`；
- 内部状态：
  - `localSlots: Map<Symbol, IrLocal>`、`globalSlots: Map<Symbol, IrGlobal>`：
    **以 Symbol 对象为键**，天然区分不同作用域的同名变量；
  - `arrayParams: Set<Symbol>`：标记数组形参，决定是"槽里存指针"还是"对象地址"；
  - `func` / `cur`：当前函数与当前基本块；
  - `breakTargets` / `continueTargets`：语句上下文栈，支持嵌套循环/switch；
  - `staticCounter`：`static` 局部变量唯一命名。
- `emit()` 在向已终结的基本块添加指令时抛 `IllegalStateException`——这属于编译器
  内部 bug 的信号，而不是源程序错误。
- 构建器不产生诊断；对语义阶段已经排除的非法组合做防御性兜底（返回 0 / 跳过），
  真正的不一致交给 `IrVerifier` 和端到端测试暴露。

### 5.2 存储模型

| SysY 对象 | IR 表示 | 访问方式 |
|---|---|---|
| 全局标量变量 | `IrGlobal`（`allocType = i32/i8`） | `load/store @name` |
| 全局常量标量 | **不分配存储** | 使用处直接 `IrConst` |
| 全局数组 / 常量数组 | `IrGlobal`（`allocType = Array(n,T)`），初值编译期折叠 | GEP + load/store |
| 局部标量 | `IrLocal`（entry 块 `alloca T`） | load/store |
| 局部常量标量 | **不分配存储** | 使用处直接 `IrConst` |
| 局部数组 / 常量数组 | `IrLocal`（entry 块 `alloca Array(n,T)`），初始化逐元素 store | GEP + load/store |
| 标量形参 | `IrParam` + entry 块一个 `alloca T` 槽 | 入口 store，后续按局部变量 |
| 数组形参 | `IrParam`（类型 `T*`）+ 一个 `alloca T*` 槽 | 取用时先 load 槽得到元素指针 |
| `static` 局部 | 模块级 `IrGlobal`（`internal`） | 名字唯一，跨调用保持 |
| 字符串字面量 | `IrString`（模块字符串池，去重） | GEP 下标 0 得到 `i8*` |

所有 `alloca` 都插到 entry 块开头（LLVM 惯例），因此输出中局部变量的
`alloca` 顺序与声明顺序相反；这不影响语义，`MipsEmitter` 的栈帧按值扫描分配，
也不依赖顺序。

### 5.3 函数与形参

- `FuncDef`：返回类型 `void/i32/i8`；创建 `IrFunction`，entry 即当前块；
- 每个形参：
  1. `func.addParam(name.scopeId, valueType)` 产生 `IrParam`；
  2. 在 entry 新建 `IrLocal`（标量槽或指针槽）；
  3. `store` 把 `IrParam` 存入槽；
  4. 数组形参登记到 `arrayParams`；
- `MainFuncDef`：固定 `main(): i32`，无参数；
- `finishFunction()`：若当前块未终结，补 `ret void` 或 `ret 0`；
  这样即使源码依赖文法保证的末尾 return，IR 也始终满足"块有终结指令"。

### 5.4 全局、常量与数组初值

- `genGlobalDecl` 走 `Decl → ConstDecl/VarDecl → ConstDef/VarDef` 三层；
- 数组长度用 `ConstEvaluator.evalInt` 求值；
- 初值支持三种形态（`AstType.InitKind`）：
  - 单个表达式/常量：标量；
  - `{...}`：逐元素求值，缺省补 0；
  - 字符串：解码为字节，写入 char 数组，缺省补 0；
- 全局数组的初值在编译期折叠成 `int[]`，直接进 `IrGlobal.init`；
- 局部数组的初值生成逐元素 `GEP + STORE`；
- 常量标量在 `genGlobalDef` / `genLocalDef` 里只写 `Symbol.constValue`、
  不分配存储；常量数组仍分配存储（需要下标访问），同时保留 `constArray` 供常量表达式求值。

### 5.5 表达式 lowering

| AST 节点 | 生成方式 |
|---|---|
| `EXP` / `CONST_EXP` / `COND` / `PRIMARY_EXP` | 透明节点，递归第一个孩子 |
| `NUMBER`（int） | `IrConst.i32` |
| `NUMBER`（char） | 解码转义，`IrConst.i8`（0..255） |
| `LVal` 标量 | 常量直接折叠；否则 `load` |
| `LVal` 数组元素 | 先 `GEP` 算元素地址，再 `load` |
| `LVal` 数组整体 | 首元素指针（数组到指针的 decay），用于传参 / `printf("%s")` |
| 一元 `+` | 直接返回操作数 |
| 一元 `-` | `sub 0, x`（保持 char 的模 256） |
| 一元 `!` | `icmp eq x, 0`，结果 i32 0/1 |
| 显式转换 `(int)` | `zext i8 → i32` |
| 显式转换 `(char)` | `trunc i32 → i8` |
| `MulExp` / `AddExp` | 按 `opTokens` 从左到右串成 `BIN` 链 |
| `RelExp` / `EqExp` | 逐级 `ICMP`，结果统一 i32 0/1；混合 char/int 时先 `zext` |
| 逻辑 `&&` / `\|\|` 作为值 | 基本块 + 结果槽写 0/1（见 5.6） |
| 函数调用 | 用户函数：查 `IrFunction`，按签名 `CALL`；运行时库：按名字 `CALL` |

类型规则（与前端语义一致，IR 只负责落实）：

- `char` 是 8 位无符号：算术结果模 256；除法/取余用 `udiv/urem`；比较用
  `ult/ule/ugt/uge`；
- `int` 是 32 位有符号：`sdiv/srem`、`slt/sle/sgt/sge`；
- 关系/相等表达式的结果是 `i32` 0/1；连写比较（`a < b < c`）时把前一个结果
  与 char 操作数统一到 i32 再比较；
- 求值顺序固定为从左到右（包括实参），保证可复现。

### 5.6 条件与短路

`genCond(node, trueB, falseB)` 不把条件物化成 0/1，而是直接生成到两个目标块的
控制流：

- `LOrExp`：从前到后，每个中间操作数为假时进入下一个判断块，为真直接跳到 `trueB`；
- `LAndExp`：每个中间操作数为真时进入下一个判断块，为假直接跳到 `falseB`；
- `!x`：交换 `trueB` / `falseB`；
- 其他表达式：先 `genExpr`，再 `COND_BR`。

当 `&&` / `||` 出现在"值上下文"（赋值、实参、初值等）时，走 `genLogicalValue`：
分配一个 i32 结果槽，`trueB` 写 1、`falseB` 写 0，汇合块 `load` 结果。
这样不需要 phi，也不会改变短路求值语义。

### 5.7 语句与控制流

| 语句 | 生成 |
|---|---|
| 赋值 | 先算左值地址（`genAddr`），再算右值，`STORE`；数组整体赋值在语义阶段已被拒绝 |
| `if` | `thenB` / `elseB` / `endB`，`genCond` 分流，未终结则补 `br endB` |
| `while` | `condB` / `bodyB` / `endB`；`continue` → `condB`，`break` → `endB` |
| `switch` | 先建 `endB` 和各 case 块；按源码顺序生成 `ICMP eq` 分发链；case 体之间用 `br` 保留 C 风格贯穿；`break` → `endB` |
| `break` / `continue` | 从上下文栈取目标块，`br` |
| `return` | `genExpr`（若有），`RET`；非 void 函数缺省补 0 |
| `printf` | 见 5.8 |
| Block / 表达式语句 | 递归；当前块一旦终结，后续不可达语句不再生成 |

`breakTargets` / `continueTargets` 用栈维护，所以循环里套 `switch`、`switch` 里套循环
都能找到正确的目标；`continue` 在 `switch` 中不会被误接到 `switch` 的 `endB`
（语义阶段已保证 `continue` 只能在循环内）。

### 5.8 `printf` 展开

`printf` 不生成对 LLVM `printf` 的调用，而是按格式串展开成运行时库调用：

1. **先求值全部实参**（保持源码顺序和副作用）；
2. 解码格式串（支持 `\n` 等转义）；
3. 扫描格式串：文本片段累积后登记为 `IrString`，用 `put_string` 输出；
4. `%d` → `put_int`，`%c` → `put_char`，`%s` → `put_string`；
5. 非 `%d/%c/%s` 的 `%` 按普通字符处理。

这样 LLVM 和 MIPS 两端共用同一套 I/O 语义，也不需要链接 C 标准库。

### 5.9 确定性与防御性

- 临时值、标签、字符串编号全部确定性分配；
- 模块的全局/函数/字符串池使用 `LinkedHashMap`，遍历顺序等于登记顺序；
- 所有表达式、实参、初值都从左到右求值；
- 防御性兜底只针对"语义阶段保证不会发生"的情况（缺标注、非法组合），
  不会吞掉真实源程序的错误——错误程序根本到不了这里。

---

## 6. `IrVerifier`：把不变量变成可执行检查

`IrVerifier.verify(IrModule)` 在优化之后、两个后端之前运行。检查分为四组：

| 组 | 检查内容 |
|---|---|
| 模块级 | 全局名/函数名不重复；全局数组初值长度等于数组长度 |
| 函数级 | 返回类型非空；entry 存在；形参 index 连续、类型非 void |
| 基本块级 | 非空；最后一条是终结指令；终结指令不在中间；`alloca` 只在 entry |
| 指令级 | load/store 的地址元素类型；GEP 基址是指针、下标是 i32、结果元素类型正确；BIN 三处类型一致；ICMP 谓词与类型匹配；ZEXT/TRUNC 类型方向正确；BR/COND_BR 目标存在；RET 与函数返回类型一致 |
| 调用 | 用户函数：被调函数在本模块、返回类型一致、实参个数/类型逐一匹配；运行时函数：必须是 6 个之一且签名精确匹配；非 void 调用必须有结果 |

为什么值得单独写：

- 手写 IR 最容易错的是**类型化指针下的地址类型**（`i32*` 还是 `i8*`、GEP 的结果
  是 T* 还是 [n x T]*），这类错误在 LLVM 文本里不一定立刻报，在 MIPS 上可能表现为
  静默的错误访问；
- 先自检再输出，可以把"生成了一份能编译但语义错误的 IR"变成"在编译器内部立即失败"；
- 驱动捕获自检异常后**不写任何目标文件**，避免生成半成品。

---

## 7. LLVM IR 后端

`sysy/codegen/LlvmEmitter.java`（214 行）：`IrModule → String`。

### 7.1 方言与模块布局

按 `LLVM题目说明.txt` 固定：

```
; Generated by SysY compiler (LLVM IR)
target datalayout = "..."
target triple = "x86_64-pc-linux-gnu"

declare i8  @get_char()
declare i32 @get_int()
declare void @get_string(i8* %0, i32 %1)
declare void @put_int(i32 %0)
declare void @put_char(i8 %0)
declare void @put_string(i8* %0)

@.str0 = private unnamed_addr constant [N x i8] c"...", align 1
@g = global i32 3

define i32 @main() {
entry:
  ...
}
```

- 6 个运行时函数**全部声明**（题目只要求声明实际使用的函数；实现选择全部声明，
  LLVM 允许未使用的 `declare`，输出也更稳定、便于检查）；
- 使用**类型化指针** `i8*` / `i32*`，而不是 opaque `ptr`，兼容评测机的旧版 LLVM；
- 全局常量数组仍输出为 `global`（不是 LLVM `constant`），因为实现里它是可寻址对象；
  标量常量不分配全局存储，使用处直接写字面量。

### 7.2 类型与值映射

| IR | LLVM |
|---|---|
| `I32` / `I8` / `VOID` | `i32` / `i8` / `void` |
| `PTR(T)` | `T*` |
| `ARRAY(n,T)` | `[n x T]` |
| `IrConst` | 十进制字面量（i8 也按 0..255 输出） |
| `IrTemp` / `IrParam` / `IrLocal` | `%name` |
| `IrGlobal` / `IrString` | `@name` |

### 7.3 指令映射

| IR | LLVM 文本 |
|---|---|
| `ALLOCA` | `%x = alloca T` |
| `LOAD` | `%t = load T, T* p` |
| `STORE` | `store T v, T* p` |
| `GEP` | `getelementptr inbounds ...`（见 7.4） |
| `BIN` | `%t = add/sub/mul/sdiv/srem/udiv/urem T a, b` |
| `ICMP` | `%t.i1 = icmp pred T a, b` + `%t = zext i1 %t.i1 to i32` |
| `ZEXT` / `TRUNC` | `zext` / `trunc` |
| `CALL` | `[%t = ]call ret @name(args)` |
| `BR` | `br label %L` |
| `COND_BR` | `%ccN = icmp ne T cond, 0` + `br i1 %ccN, label %T, label %F` |
| `RET` | `ret void` / `ret T v` |
| `UNREACHABLE` | `unreachable` |

两个实现细节：

- IR 内部把比较结果统一表示为 i32 0/1，而 LLVM `icmp` 产生 `i1`，所以 emitter
  自动补一条 `zext i1 → i32`，中间值命名为 `%tN.i1`；
- `COND_BR` 的条件可能是 i32 也可能是 i8，emitter 统一生成
  `icmp ne T cond, 0`，再 `br i1`，避免在 IR 里引入 i1 类型。

### 7.4 GEP 的两套写法

`GEP` 的基址类型决定写法：

- 基址是 `PTR(ARRAY(n,T))`（全局数组、局部数组对象的地址）：
  ```llvm
  %p = getelementptr inbounds [n x T], [n x T]* %base, i32 0, i32 %idx
  ```
  先解引用数组对象（`i32 0`），再取第 `idx` 个元素；
- 基址是 `PTR(T)`（数组形参、已经 decay 的指针、字符串首元素）：
  ```llvm
  %p = getelementptr inbounds T, T* %base, i32 %idx
  ```

字符串 `@.str` 的类型是 `[N x i8]*`，所以传给 `put_string` 前先做一次
`getelementptr [N x i8], [N x i8]* @.str, i32 0, i32 0`，得到 `i8*`。

### 7.5 为什么直接生成文本

Java 8 环境没有可用的 LLVM 库，因此 emitter 直接拼 LLVM IR 文本。为了让这种
"手写文本"可控，做了三件事：

1. IR 设计时刻意只使用 LLVM 的一小撮基础指令（无 phi、无异常、无向量）；
2. `IrVerifier` 先检查内部类型一致，再输出；
3. 测试脚本用 llvmlite 对 `llvm_ir.txt` 做 `parse_assembly` + `verify`，
   把"文本语法错误"和"IR 设计错误"分开暴露。

---

## 8. MIPS 后端

`sysy/codegen/MipsEmitter.java`（423 行）：`IrModule → String`，面向 MARS。

### 8.1 总体策略：栈帧即寄存器文件

不做寄存器分配，也不做指令调度。每个：

- 临时值 → 4 字节栈槽；
- 局部变量/alloca → 按对象大小分配的栈槽；
- 形参 → 4 字节栈槽；

指令之间不假设任何寄存器跨指令存活。这是**正确性优先**的保守策略：
生成规则简单、可局部验证，代价是代码体积和访存次数偏大。`Frame` 内部类把
"值 → 栈槽偏移"集中在一处，后续做寄存器分配/mem2reg 时替换这里即可。

### 8.2 两遍式函数生成

`MipsEmitter.emit` 的顺序：

1. `buildDataLabels`：给全局、static、字符串分配标签；
2. `emitData`：输出 `.data` 段；
3. 输出 `.text`、`__entry: j main`；
4. 逐函数：
   - **第一遍**：`new Frame(f)` 扫描形参和所有指令，给每个需要存储的值分配偏移，
     算出帧大小；
   - **第二遍**：输出 prologue，再逐基本块、逐指令降低。

`Frame` 的分配顺序：

```
偏移 0 开始：
  形参 0..n-1          每个 4 字节
  所有 ALLOCA 结果       max(4, allocType.sizeInBytes())，按 4 对齐
  其余有结果的指令        每个 4 字节
末尾：
  $ra                  frameSize - 4
  $fp                  frameSize - 8
frameSize = align8(上面总偏移 + 8)
```

注意：Frame 扫描时会遇到任意块里的 alloca，但 `IrVerifier` 保证 alloca 只在 entry；
即使将来放宽，分配逻辑也不受影响。

### 8.3 栈帧与调用约定

```
高地址
  +--------------------------+  <- 调用者的 $sp
  | 第 5+ 个实参（调用者压）  |
  +--------------------------+  <- 被调者 prologue 后 $sp + frameSize
  | $ra / $fp                |  frameSize-4 / frameSize-8
  +--------------------------+
  | 形参槽 / 局部槽 / 临时槽   |  0 .. frameSize-9
  +--------------------------+
低地址                        <- 当前 $sp
```

自定义但全函数一致的约定：

- 实参 0–3 放 `$a0`–`$a3`；第 5 个起由调用者在 `$sp` 下方连续存放，
  `jal` 前 `addiu $sp, $sp, -4*n`，返回后恢复；
- 被调者 prologue 后从 `frameSize + 4*(i-4)($sp)` 读取栈上传参，复制到自己的形参槽；
- 返回值放 `$v0`；char 返回值 `andi 0xff` 归一化；
- 调用时先把所有实参算到槽里，再装载寄存器，避免求值覆盖 `$a0-$a3`；
- `main` 的 `return` 用 MARS 17 号系统调用退出（`$a0` = 返回值）；
- 其他函数用 `$ra/$fp` 恢复并 `jr $ra`；
- `UNREACHABLE` 用 10 号系统调用退出。

### 8.4 指令选择

| IR | MIPS |
|---|---|
| `LOAD` | 地址 → `$t1`；`lw`/`lbu` `$t0, 0($t1)`；结果存槽 |
| `STORE` | 值 → `$t0`，地址 → `$t1`；`sw`/`sb` |
| `GEP` | 基址 `$t0` + 下标 `$t1` × 元素大小；4 字节用 `sll 2`，1 字节不加偏移 |
| `BIN` int | `addu` / `subu` / `mul` / `div` + `mflo`/`mfhi`（有符号） |
| `BIN` char | 同上，`divu` 处理除/余，结果 `andi 0xff` |
| `ICMP` | `eq/ne` 用 `xor` + `sltiu/sltu`；关系用 `slt/sltu`，`<=/>=` 反转加 `xori 1` |
| `ZEXT`/`TRUNC` | `andi 0xff` |
| `BR` | `j label` |
| `COND_BR` | `bne $t0, $zero, true` + `j false` |
| `CALL` 用户函数 | 见 8.3；`jal` |
| `CALL` 运行时 | 系统调用，见 8.5 |
| `RET` | 见 8.3 |
| `ALLOCA` | 不发射指令（槽已预分配） |

char 的语义：所有 char 值在寄存器里保持 0..255；算术后 `andi 0xff` 实现模 256；
比较用无符号指令；`load` 用 `lbu`，`store` 用 `sb`。

### 8.5 运行时库 → MARS 系统调用

| SysY 函数 | 系统调用 | 说明 |
|---|---|---|
| `get_int` | 5 | 结果直接存槽 |
| `get_char` | 12 | 结果 `andi 0xff` |
| `get_string` | 8 | `max_len <= 0` 时跳过调用（与 libsysy 语义一致） |
| `put_int` | 1 | `$a0` = 值 |
| `put_char` | 11 | `$a0` = 值 |
| `put_string` | 4 | `$a0` = 字符串地址 |

不链接 libsysy，所有 I/O 都由生成的汇编自行完成。

### 8.6 数据段与标签

- 全局 int：`.align 2` + `.word`；
- 全局 char / 字符串：`.align 0` + `.byte`；字节值转成 -128..127 输出，避免 MARS 警告；
- 标签：
  - 全局变量 `g_<name>`，static 局部 `st_<序号>`，字符串 `str_<序号>`；
  - 函数 `fn_<name>`，`main` 保持 `main`；
  - 基本块 `fn_<name>.L<k>`，entry 不加标签（直接顺延）；
- `.text` 开头 `__entry: j main`，不依赖函数顺序；
- 标签中的 `.` 是合法的，且源码标识符不含 `.`，不会冲突。

### 8.7 取舍

- **不做寄存器分配**：代码偏大，但 O0 正确性容易保证；
- **不做延迟槽填充**：按 MARS 默认设置（未开启 delayed branching）验证；
- **不做叶子函数优化**：所有函数统一 prologue/epilogue，规则一致；
- **Frame 是后续优化的明确替换点**：寄存器分配、mem2reg、栈槽复用都可以在这里做。

---

## 9. 优化框架

要求文档明确说后续要参加竞速排序、需要预留优化接口，所以中端一开始就把
"优化"作为独立阶段：

```java
public interface IrPass {
    String name();
    void run(IrModule module);   // 原地修改
}
```

```
Optimizer.optimize(module, level)
  level <= 0 : 直接返回（O0）
  level >= 1 : ConstantFoldingPass
  level >= 2 : 目前与 O1 相同（预留）
```

当前只实现**局部常量折叠** `ConstantFoldingPass`：

- 按函数、按基本块顺序扫描；
- 记录本函数内"临时值 → 常量"的映射；
- 把后续指令的操作数替换成常量；
- 对 `BIN` / `ICMP` / `ZEXT` / `TRUNC`，若操作数全是常量则直接算出结果，
  删除指令并登记结果常量；
- 安全边界：
  - 除数为 0 不折叠；
  - `Integer.MIN_VALUE / -1` 不折叠（避免改变溢出行为）；
  - `char` 的除余/比较按无符号处理；
  - 不做支配树/活跃变量等数据流分析（只按遍历顺序登记已折叠的常量）、
    不做死代码删除、不改变控制流。

默认 `-O0`，保证与前端语义完全一致；O1/O2 只做这种保守折叠。测试脚本支持
`--opt-diff`，要求同一用例 O0 与 O1 的**运行输出**完全一致。

---

## 10. 驱动接入与输出

`Compiler.main` 在原前端的语义分析之后接入：

```java
String llvmText = null, mipsText = null;
if (!diagnostics.hasErrors()) {
    try {
        IrModule ir = new IrBuilder(compUnit).build();
        Optimizer.optimize(ir, optLevel);
        IrVerifier.verify(ir);
        llvmText = new LlvmEmitter().emit(ir);
        mipsText = new MipsEmitter().emit(ir);
    } catch (RuntimeException e) {
        llvmText = null;
        mipsText = null;              // 不输出半成品
        System.err.println("code generation failed: " + e);
        e.printStackTrace();
    }
}
```

输出矩阵：

| 情况 | `error.txt` | `symbol.txt` | `llvm_ir.txt` | `mips.txt` |
|---|---|---|---|---|
| 前端有错误 | 写 | 不写 | 不写 | 不写 |
| 无错误、代码生成成功 | 删除旧文件 | 写 | 写 | 写 |
| 无错误、中端内部异常 | 删除旧文件 | 写 | 不写 | 不写 |

其他驱动细节：

- 每次运行先删除旧的四个输出，避免连跑多个样例读到过期文件；
- 文本文件用 UTF-8 无 BOM、`\n` 换行；
- `--opt / -O1 / -O2` 开启优化（当前为常量折叠），`-O0` 关闭（默认）；
- `-v` 只影响控制台摘要，不影响文件内容。

平台要求所有 `.java` 位于默认包，而工程内部按 `sysy.*` 分包。`tools/make_submission.py`
负责：

1. 收集第一层 `Compiler.java` 与 `sysy/**/*.java`；
2. 去掉 `package` 声明和工程内部 `import`，平铺到 `submit/`；
3. 复制 `config.json` 和样例 `testfile.txt`；
4. 编译 `submit/` 并在样例上实际跑一遍。

因此本地开发保持分包结构，提交前重新生成 `submit/`。

---

## 11. 验证方式

代码生成的正确性用五层手段保证：

### 11.1 端到端用例（81 个）

`tools/codegen_tests/` 下 81 个 `.sy` 程序，`cases.json` 记录每个用例的标准输入和
期望输出。`tools/run_codegen_tests.py` 对每个用例：

1. 编译工程（`javac`），在临时目录把用例复制成 `testfile.txt`；
2. 运行 `Compiler`，要求**不产生 `error.txt`**，且 `llvm_ir.txt`、`mips.txt` 都存在；
3. 若安装了 llvmlite，解析并 `verify()` LLVM IR；
4. 用 MARS 运行 `mips.txt`，与期望输出逐字节比较；
5. `--opt-diff` 时再用 `--opt` 编译一次，要求 O0/O1 运行输出一致。

本次复核运行结果：**81/81 通过**。

### 11.2 LLVM 语义用例（18 个）

`tools/jit_tests/` 下的程序不含 I/O，`main` 直接返回计算结果。
`tools/run_llvm_jit_tests.py` 用 llvmlite JIT 执行生成的 `llvm_ir.txt`，检查 `main`
返回值。这样可以在不经过 MIPS 后端的情况下，独立验证 LLVM IR 的语义
（数组、循环、switch、char、static 等）。

### 11.3 随机差分

开发期用随机生成的 SysY 程序与 gcc（`-fwrapv`）参考实现做差分，覆盖算术、
循环、数组、函数调用等组合；100 个随机程序结果全部一致。`tools/samples/coverage1.sy`、
`coverage2.sy` 也分别与 gcc 输出对拍。

### 11.4 前端回归

`tools/mutation_sweep.py` 对正确样例逐个删除终结符，检查错误恢复仍只报一条。
代码生成阶段不修改前端诊断逻辑，这个脚本用于确认"只加标注"没有破坏原有行为。

### 11.5 提交形态验证

`tools/make_submission.py --zip` 生成 `submit/` 与 `Compiler_submit.zip` 后，
实际解压、编译、在 MARS 上运行样例，确认平台要求的默认包平铺结构可用。

---

## 12. 设计决策汇总

| 决策 | 备选 | 选择理由 | 代价 |
|---|---|---|---|
| 自定义 typed IR，两个 emitter | AST 直接拼 LLVM 文本；以 LLVM 文本为唯一 IR | 目标无关、可自检、可加 pass、MIPS 不需解析文本 | 多一层 lowering |
| 内存模型（alloca + load/store） | SSA + phi | 后端简单、短路/switch 不需要 phi、正确性优先 | O0 代码冗长，优化空间留待 pass |
| 一份 `IrModule` 同时喂两个后端 | 分别从 AST 生成 LLVM 和 MIPS | 语义只实现一次，两端不会漂移 | IR 必须同时满足两个目标 |
| 类型化指针 `i8*`/`i32*` | opaque `ptr` | 匹配评测机旧版 LLVM 与运行时声明 | 新版 LLVM 需要升级，本地用 verifier 兜底 |
| 比较结果在 IR 里统一为 i32 | IR 内使用 i1 | MIPS 的比较天然产 0/1；LLVM 端补一条 zext 即可 | LLVM 输出多一条指令 |
| MIPS 全部值落栈帧 | 寄存器分配 | O0 正确性容易保证；Frame 留作替换点 | 代码体积/访存偏大 |
| 通用指令类 + 字段 | 每条指令一个类 | 文件少、扩展 op 成本低 | 字段并集，需要 verifier 约束 |
| 运行时函数全部声明 | 只声明用到的 | 输出稳定、便于检查 | 可能有未使用声明（题目允许） |
| 优化框架先搭、只做常量折叠 | 一步做完多种优化 | 满足"预留接口"要求，默认 O0 不改变语义 | 当前优化收益有限 |

---

## 13. 扩展点

### 13.1 新增一条 IR 指令

1. `IrOp` 加枚举；
2. `IrInstruction` 加静态工厂（约束字段）；
3. `IrVerifier.verifyInstruction` 加类型/结构检查；
4. `LlvmEmitter.emitInstruction` 与 `MipsEmitter.emitInstruction` 各加映射；
5. 若需要 MIPS 栈槽，`Frame` 已按 `inst.result` 自动分配，一般不用改；
6. 跑 `run_codegen_tests.py --opt-diff`。

### 13.2 新增优化 pass

1. 实现 `IrPass`（`name()` + `run(IrModule)`）；
2. 在 `Optimizer.optimize` 按级别注册；
3. 保持 IR 不变量，必要时扩展 `IrVerifier`；
4. 用 `--opt-diff` 验证 O0/O1 输出一致；
5. 需要分析基础设施（支配树、活跃变量）时，在 `sysy/opt` 内新增，不污染 IR 模型。

### 13.3 新增后端

实现 `emit(IrModule) → String`，映射 13 个 op 和 6 个运行时函数即可；
前端、IR 构建器、优化都不需要改。

### 13.4 新增源语言结构

若能用现有 IR op 表达，只需在 `IrBuilder` 加对应 lowering；
若需要新类型/新 op，按 13.1 扩展。前端仍按原有流程加词法/语法/语义，
IR 只消费语义阶段已经标注好的信息。

---

## 附录 A：代码生成相关文件

| 文件 | 行数（约） | 职责 |
|---|---:|---|
| `sysy/ir/IrType.java` | 88 | 类型与 LLVM 类型名 |
| `sysy/ir/IrValue.java` + `IrConst/IrTemp/IrParam/IrLocal/IrGlobal/IrString` | 156 | 值体系 |
| `sysy/ir/IrInstruction.java` | 170 | 通用指令与工厂 |
| `sysy/ir/IrOp.java` | 18 | 13 种操作码 |
| `sysy/ir/IrBasicBlock.java` | 37 | 基本块 |
| `sysy/ir/IrFunction.java` | 58 | 函数、编号、局部名唯一化 |
| `sysy/ir/IrModule.java` | 49 | 模块、字符串池 |
| `sysy/ir/IrBuilder.java` | 955 | AST → IR |
| `sysy/ir/ConstEvaluator.java` | 253 | 常量表达式求值 |
| `sysy/ir/IrVerifier.java` | 198 | IR 自检 |
| `sysy/opt/IrPass.java` | 18 | pass 接口 |
| `sysy/opt/Optimizer.java` | 33 | 按级别组装 pass |
| `sysy/opt/ConstantFoldingPass.java` | 122 | 局部常量折叠 |
| `sysy/codegen/LlvmEmitter.java` | 214 | IR → LLVM IR 文本 |
| `sysy/codegen/MipsEmitter.java` | 423 | IR → MIPS32 汇编 |

前端适配文件：

| 文件 | 改动 |
|---|---|
| `sysy/parser/ASTNode.java` | +`opTokens`、+`symbol` |
| `sysy/parser/Parser.java` | 6 处链式表达式记录运算符 |
| `sysy/semantic/Symbol.java` | +`isGlobal`、`isParam`、`arrayLength`、`constValue`、`constArray` |
| `sysy/semantic/SemanticAnalyzer.java` | 在声明/形参/左值/调用处挂 `symbol`、填标志 |
| `Compiler.java` | 接入中端/后端、`--opt`、输出 `llvm_ir.txt`/`mips.txt` |
| `config.json` | `objectCode: LLVM → MIPS` |

---

## 附录 B：IR 指令 → LLVM / MIPS 对照

| IR | LLVM | MIPS |
|---|---|---|
| `ALLOCA` | `alloca T` | 预分配栈槽，不发射 |
| `LOAD` | `load T, T* p` | `lw`/`lbu` |
| `STORE` | `store T v, T* p` | `sw`/`sb` |
| `GEP` | `getelementptr inbounds ...` | 基址 + 下标 × 元素大小 |
| `BIN` | `add/sub/mul/sdiv/srem/udiv/urem` | `addu/subu/mul/div(u)` + `mflo/mfhi` |
| `ICMP` | `icmp` + `zext i1` | `slt/sltu` 等，结果 0/1 |
| `ZEXT` | `zext i8 → i32` | `andi 0xff` |
| `TRUNC` | `trunc i32 → i8` | `andi 0xff` |
| `CALL` 用户 | `call @fn` | `jal fn_*` |
| `CALL` 运行时 | `call @get_* / @put_*` | MARS syscall 5/12/8/1/11/4 |
| `BR` | `br label %L` | `j L` |
| `COND_BR` | `icmp ne` + `br i1` | `bne` + `j` |
| `RET` | `ret void/T v` | `jr $ra`；main 用 syscall 17 |
| `UNREACHABLE` | `unreachable` | syscall 10 |

---

## 附录 C：一个程序的完整走查

输入：

```c
int g = 3;
int main() {
  int a = 5;
  int b = a * 2 + g;
  printf("%d\n", b);
  return b;
}
```

`IrBuilder` 生成的内存 IR（按 LLVM 文本展开后的结构）：

```
@.str0 = [2 x i8] c"\0A\00"      ; printf 的 "\n"
@g = global i32 3

main:
  %b.2 = alloca i32             ; entry 块开头的局部槽
  %a.2 = alloca i32
  store i32 5, i32* %a.2
  %t0 = load i32, i32* %a.2
  %t1 = mul i32 %t0, 2
  %t2 = load i32, i32* @g
  %t3 = add i32 %t1, %t2
  store i32 %t3, i32* %b.2
  %t4 = load i32, i32* %b.2
  call void @put_int(i32 %t4)
  %t5 = getelementptr inbounds [2 x i8], [2 x i8]* @.str0, i32 0, i32 0
  call void @put_string(i8* %t5)
  %t6 = load i32, i32* %b.2
  ret i32 %t6
```

对应的 `llvm_ir.txt` 片段：

```llvm
@g = global i32 3

define i32 @main() {
entry:
  %b.2 = alloca i32
  %a.2 = alloca i32
  store i32 5, i32* %a.2
  %t0 = load i32, i32* %a.2
  %t1 = mul i32 %t0, 2
  %t2 = load i32, i32* @g
  %t3 = add i32 %t1, %t2
  store i32 %t3, i32* %b.2
  ...
  call void @put_int(i32 %t4)
  %t5 = getelementptr inbounds [2 x i8], [2 x i8]* @.str0, i32 0, i32 0
  call void @put_string(i8* %t5)
  ret i32 %t6
}
```

对应的 `mips.txt` 片段：

```mips
.data
.align 2
g_g:
  .word 3
.align 0
str_0:
  .byte 10, 0

.text
.globl main
__entry:
  j main

main:
  addiu $sp, $sp, -48
  sw $ra, 44($sp)
  sw $fp, 40($sp)
  move $fp, $sp
  li $t0, 5
  addiu $t1, $sp, 4
  sw $t0, 0($t1)
  ...
  lw $a0, 24($sp)
  li $v0, 1
  syscall
  la $t0, str_0
  li $t1, 0
  addu $t0, $t0, $t1
  ...
  li $v0, 4
  syscall
  ...
  move $a0, $v0
  li $v0, 17
  syscall
```

可以看到：

- 所有局部变量在 entry 块 `alloca`，访问一律 load/store；
- `printf("%d\n", b)` 被展开成 `put_int` + `put_string`；
- MIPS 每个值一个栈槽，`Frame` 统一分配；
- 字符串在数据段以字节数组存放，`la` 取地址；
- `main` 的返回走 syscall 17。

---

## 附录 D：复现命令

```bash
# 编译编译器
javac -encoding UTF-8 -d out -sourcepath . Compiler.java

# 在放有 testfile.txt 的目录运行
java -cp <out目录> Compiler -v

# 代码生成回归（81 例：LLVM 校验 + MARS 运行 + 期望输出）
python tools/run_codegen_tests.py

# 额外做 O0/O1 输出一致对比
python tools/run_codegen_tests.py --opt-diff

# LLVM IR 语义回归（18 例，需要 llvmlite）
python tools/run_llvm_jit_tests.py

# 前端错误恢复回归
python tools/mutation_sweep.py

# 生成平台提交目录（会重新编译并跑样例）
python tools/make_submission.py --zip
```
