# 项目导读与新增文法指南

| 项 | 内容 |
|---|---|
| 适用对象 | 第一次接触本项目、之后需要新增文法的同学 |
| 目标 | 看懂每个模块在做什么；能按步骤新增一条文法并测试 |
| 配套文档 | `README.md`（运行/参数）、`DESIGN.md`（完整设计）、`AST_TO_IR.md`（AST → IR）、`CODEGEN_ARCHITECTURE.md`（中端与双后端） |
| 当前阶段 | 词法、语法、语义、中间代码（LLVM 风格内存 IR）、常量折叠、LLVM IR 输出、MIPS 后端均已完成 |

> 这份文档是**入门 + 操作手册**，不是完整设计文档。
> 第一次读代码时按本文的顺序走；需要理解“为什么这样设计”时再查 `DESIGN.md` 的对应章节。

---

## 0. 建议阅读顺序

1. **第一次接触项目**：第 1 章（心智模型）→ 第 2 章（文件地图）→ 第 3 章（模块逐个看）→ 第 4 章（跟一个程序走一遍）。
2. **准备加文法**：第 5 章（总流程）→ 第 6 章（`do-while` 完整例子）→ 第 7 章（`+=` 完整例子）→ 第 8–10 章（语义、错误恢复、测试）。
3. **遇到具体问题**：第 11 章（常见坑）→ 第 12 章（接 IR/LLVM/MIPS 的扩展清单）→ 第 13 章（速查表）。
4. **不要一上来通读 `DESIGN.md`**：它更像“设计评审材料”；先建立前端直觉，需要看代码生成时再读第 7–9 章。
5. **动手之前先跑一次**：按 `README.md` 的“怎么运行”编译并跑一个样例，确认 `error.txt` / `symbol.txt` 能正常生成，再开始读代码。

---

## 1. 先建立心智模型

### 1.1 编译器不是解释器

这个程序**不解释执行 SysY**，而是做完整的编译：

1. 把源文件切成**记号**（token）；
2. 把记号组装成**语法树**（AST）；
3. 检查名字、类型、作用域等语义规则；
4. 无错误时生成 LLVM IR（`llvm_ir.txt`）和 MIPS 汇编（`mips.txt`），由 MARS 执行 MIPS。

所以：

- 一段正确的程序，除了 `symbol.txt`，还能得到可运行的 `mips.txt`；
- 新增文法后，除了错误码/符号表，还要用 `tools/run_codegen_tests.py` 验证生成的代码能跑出预期结果；
- 有错误的程序只写 `error.txt`，不会进行代码生成。

### 1.2 流水线

```
testfile.txt
    │
    ▼
┌─────────┐   List<Token>   ┌─────────┐    AST     ┌──────────────────┐
│  Lexer  │ ──────────────► │ Parser  │ ─────────► │ SemanticAnalyzer │
└─────────┘                 └─────────┘            └──────────────────┘
                                                          │
                                              SymbolTable + 诊断
                                                          │
                                                          ▼
                                              error.txt 或 symbol.txt
```

三个阶段都往同一个 `Diagnostics` 里写错误。最后由 `Compiler` 统一判断：

- 有任何错误 → 写 `error.txt`（每行 `行号 错误码`）；
- 没有错误 → 写 `symbol.txt`（每行 `作用域编号 名字 类型`），并继续：

```
AST → IrBuilder → IrModule → Optimizer → IrVerifier
                                     ├→ LlvmEmitter → llvm_ir.txt
                                     └→ MipsEmitter → mips.txt
```

代码生成的导读见文件地图中的 `sysy/ir`、`sysy/opt`、`sysy/codegen`；
新增文法时还要在 `IrBuilder` 补 lowering 分支（见第 5 章的扩展点）。

### 1.3 三个核心数据对象

| 对象 | 谁产生 | 谁使用 | 你可以把它理解成 |
|---|---|---|---|
| `Token` | `Lexer` | `Parser` | 带行号的“单词” |
| `ASTNode` | `Parser` | `SemanticAnalyzer`、`IrBuilder` | 一棵描述程序结构的树 |
| `Symbol` / `SymbolTable` | `SemanticAnalyzer` | `symbol.txt`、`IrBuilder` | 名字 → 类型/作用域/声明信息 |

另外还有两个贯穿全程的东西：

- `Diagnostics`：错误收集器；
- `ErrorCode`：错误码枚举（a–n）。

### 1.4 一条重要的工程约定

**用户错误是数据，不是异常。**

- 词法/语法/语义发现问题时，调用 `diagnostics.addLexer/addParser/addSemantic`；
- 不抛异常中断编译；
- 这样一次运行可以收集多个阶段的错误，并按规则过滤/排序输出。

只有“编译器自己违反了不变量”（例如语义阶段保证过的事情，中端却遇到了）才抛内部异常。

---

## 2. 文件地图

```
sysy-compiler/                    仓库根目录（5,998 行 / 37 个源文件）
├── Compiler.java                 主类：读文件 → 各阶段 → 写结果
├── sysy/
│   ├── common/                   三个阶段共用
│   │   ├── ErrorCode.java        错误码 a–n
│   │   ├── CompileError.java     一条错误（行号 + 错误码）
│   │   ├── Diagnostics.java      错误收集/过滤/排序
│   │   └── TypeName.java         5 种取值类型：int/char/int[]/char[]/void
│   ├── lexer/
│   │   ├── Lexer.java            字符 → 记号
│   │   ├── Token.java            记号（type/value/lineNum）
│   │   ├── TokenType.java        终结符常量
│   │   ├── KeywordTable.java     关键字 → TokenType
│   │   └── OperatorTable.java    运算符/界符 → TokenType
│   ├── parser/
│   │   ├── Parser.java           递归下降，一个方法对应一条产生式
│   │   ├── ASTNode.java          通用语法树节点
│   │   └── AstType.java          节点类型常量 + 语句/初值/case 形态常量
│   ├── semantic/
│   │   ├── SemanticAnalyzer.java 符号表登记 + 语义检查 + AST 标注
│   │   ├── Symbol.java           符号表条目（含常量值/数组长度）
│   │   └── SymbolTable.java      分层作用域符号表
│   ├── ir/                       中间代码（LLVM 风格内存 IR）
│   │   ├── IrBuilder.java        AST → IR
│   │   ├── ConstEvaluator.java   常量表达式求值
│   │   ├── IrVerifier.java       类型/控制流自检
│   │   └── IrType/IrValue/IrInstruction/IrBasicBlock/IrFunction/IrModule
│   ├── opt/
│   │   ├── IrPass.java           pass 接口
│   │   ├── Optimizer.java        按 -O 级别组装 pass
│   │   └── ConstantFoldingPass.java 局部常量折叠
│   └── codegen/
│       ├── LlvmEmitter.java      IR → llvm_ir.txt（类型化指针）
│       └── MipsEmitter.java      IR → mips.txt（MARS 系统调用）
├── tools/
│   ├── make_submission.py        把分包源码拍平成平台要求的提交目录
│   ├── mutation_sweep.py         错误恢复回归扫描
│   ├── run_codegen_tests.py      代码生成回归（LLVM 校验 + MARS）
│   ├── run_llvm_jit_tests.py     LLVM IR JIT 语义回归（可选）
│   ├── codegen_tests/ jit_tests/ 回归用例（81 / 18）
│   └── samples/*.sy              扫描用的正确样例
├── submit/                       平台提交用的拍平目录（make_submission.py 生成）
├── testfile.txt                  当前输入
├── config.json                   平台配置（Java + MIPS）
├── README.md                     运行/参数/仓库说明
├── DESIGN.md                     完整设计文档
├── GUIDE.md                      本文档
├── AST_TO_IR.md                  AST → IR 实现说明
└── CODEGEN_ARCHITECTURE.md       中端与双后端实现架构
```

一句话版本：

| 模块 | 一句话职责 | 关键类 |
|---|---|---|
| `common` | 错误码、错误收集、取值类型 | `ErrorCode`、`Diagnostics`、`TypeName` |
| `lexer` | 字符 → 带行号的记号 | `Lexer`、`Token`、`TokenType`、两张表 |
| `parser` | 记号 → AST，负责错误恢复 | `Parser`、`ASTNode`、`AstType` |
| `semantic` | AST → 符号表 + 语义检查 + 标注 | `SemanticAnalyzer`、`Symbol`、`SymbolTable` |
| `ir` | 标注后的 AST → 内存 IR、常量求值、自检 | `IrBuilder`、`ConstEvaluator`、`IrVerifier` |
| `opt` | IR 优化（当前常量折叠） | `IrPass`、`Optimizer`、`ConstantFoldingPass` |
| `codegen` | IR → LLVM IR / MIPS 汇编 | `LlvmEmitter`、`MipsEmitter` |
| `tools` | 打包提交、错误恢复与代码生成回归 | `make_submission.py`、`mutation_sweep.py`、`run_codegen_tests.py` |
| 驱动 | 串起各阶段、决定输出文件 | `Compiler` |

**不需要改/不要直接上传的东西：**

- `submit/`：`make_submission.py` 生成的提交目录，不要手改；
- `error.txt` / `symbol.txt` / `llvm_ir.txt` / `mips.txt`：运行产物，已在 `.gitignore` 中；
- `tools/mars/`：第三方 MARS 模拟器，**不在仓库内**；跑代码生成回归前自行下载 `Mars4_5.jar` 放入该目录；
- `.idea/`、`*.iml`：IDEA 工程配置，已在 `.gitignore` 中，不会上传。

---

## 3. 模块逐个看

### 3.1 `Compiler.java`：总调度

**职责**：程序入口、解析命令行参数、读输入、按顺序调用各阶段、决定写出哪些文件。

核心流程（`main`，省略参数解析）：

```java
String source = readSource(inputPath);          // 默认 testfile.txt，可用 -i 指定
Diagnostics diagnostics = new Diagnostics();

// ===== 前端三个阶段 =====
List<Token> tokens = new Lexer(source, diagnostics).tokenize();
ASTNode compUnit   = new Parser(tokens, diagnostics).parseCompUnit();
SemanticAnalyzer sema = new SemanticAnalyzer(diagnostics);
sema.analyze(compUnit);

// ===== 中端 / 后端（仅当无错）=====
String llvmText = null, mipsText = null;
if (!diagnostics.hasErrors()) {
    IrModule ir = new IrBuilder(compUnit).build();
    Optimizer.optimize(ir, optLevel);            // -O0 默认关闭
    IrVerifier.verify(ir);                       // 类型/控制流自检
    llvmText = new LlvmEmitter().emit(ir);
    mipsText = new MipsEmitter().emit(ir);
}

// ===== 输出：有错只写 error.txt；无错写 symbol/llvm_ir/mips =====
if (diagnostics.hasErrors()) {
    writeErrorFile(diagnostics.merged(), verbose);
} else {
    writeSymbolFile(sema.getSymtab().getSortedSymbols(), verbose);
    writeText(LLVM_FILE, llvmText, verbose);
    writeText(MIPS_FILE, mipsText, verbose);
}
```

几个细节：

- `readSource` 按行读入并补 `\n`；使用 `FileReader` 的平台默认编码（平台通常是 UTF-8）。
- `writeErrorFile` 输出 `diagnostics.merged()`，不是原始列表；`merged()` 会做消融开关过滤、排序、去重。
- `writeSymbolFile` 输出 `Symbol.typeName()` 拼出的类型名。
- `-v` / `--verbose` 只影响控制台打印，不影响文件内容。
- 中端抛 `RuntimeException` 时两个目标文件都不写（宁可评测失败，也不产出半成品）。
- 有语义错误时**不进入**中端——这是文法说明的硬约束，也省掉了一堆“错误 AST 如何 lowering”的防御代码。

**你什么时候会改它：**

- 新增输出文件/输出模式；
- 新增命令行参数；
- 调整阶段顺序或错误短路策略。

**加文法时一般不用改它。**

---

### 3.2 `sysy/common/`：三阶段共用

#### `ErrorCode`

枚举，每个常量携带输出字母码：

```java
ILLEGAL_SYMBOL("a"),
DUPLICATE_NAME("b"),
UNDEFINED_NAME("c"),
PARAM_COUNT("d"),
TYPE_MISMATCH("e"),
RETURN_MISMATCH("f"),
MISSING_RETURN("g"),
CONST_ASSIGN("h"),
MISSING_SEMICN("i"),
MISSING_RPARENT("j"),
MISSING_RBRACK("k"),
PRINTF_COUNT("l"),
BAD_BREAK_CONTINUE("m"),
SWITCH_DUP_CASE("n");
```

错误码与阶段的对应：

| 阶段 | 错误码 |
|---|---|
| 词法 | a |
| 语法 | i / j / k |
| 语义 | b–h、l–n |

新增错误码时：在枚举里加常量 → 在产生错误的地方 `diagnostics.addXxx` → 补测试。**不要随便发明新字母**；如果课程错误表没有对应码，优先用现有码中最贴近的类别。

#### `CompileError`

只有两个字段：`lineNum`、`code`。`toString()` 输出 `行号 空格 类别码`，就是 `error.txt` 的一行。

#### `Diagnostics`

错误收集器。内部按来源分三个列表：

```java
lexerErrors, parserErrors, semaErrors
```

关键方法：

| 方法 | 作用 |
|---|---|
| `addLexer(line, code)` | 词法错误 |
| `addParser(line, code)` | 语法错误 |
| `addSemantic(line, code)` | 语义错误；**同一行只保留第一条** |
| `parserMark()` / `parserRollbackTo(mark)` | 语法试探解析时，记录/撤销试探期间报的错误 |
| `hasErrors()` | 三个列表是否有错误；**不受消融开关影响** |
| `merged()` | 过滤、排序、去重后的最终输出列表 |

`merged()` 的规则（理解它，才能理解为什么有时“明明报了错却没输出”）：

1. 按 `REPORT_LEXER` / `REPORT_PARSER` / `REPORT_SEMA` 决定是否输出某阶段；
2. `NO_SEMA_ON_SYNTAX_LINE` 为真时，**与词法/语法错误同行的语义错误不输出**；
3. 按行号稳定排序；
4. 完全相同的 `(行号, 错误码)` 去重；
5. `ONLY_FIRST_ERROR` 为真时只留第一条（诊断实验用）。

`Diagnostics` 顶部有一组**消融开关**（`REPORT_*`、`BLOCK_SEMA_CODES`、`ONLY_FIRST_ERROR`、`NO_SEMA_ON_SYNTAX_LINE`）。正式提交时保持默认值；它们用于根据平台分数反推参考实现包含哪类错误。

#### `TypeName`

定义语义分析使用的 5 种**取值类型**：

```java
INT      = "int"
CHAR     = "char"
INT_ARR  = "int[]"
CHAR_ARR = "char[]"
VOID     = "void"
```

注意它与 `symbol.txt` 里的**符号类型名**不是一回事：

- `TypeName` 用于类型检查；
- `Symbol.typeName()` 负责输出 `Int`、`ConstInt`、`IntArray`、`IntFunc` 等。

新增类型时两套都要改。

---

### 3.3 `sysy/lexer/`：字符 → 记号

#### `Token`

```java
type    // TokenType 里的常量，例如 INTTK、IDENFR
value   // 原文，例如 "int"、"a"、"123"、"'c'"
lineNum // 行号（1 起始）
```

#### `TokenType`

所有终结符的字符串常量：

- 标识符/常量：`IDENFR`、`INTCON`、`CHARCON`、`STRCON`；
- 关键字：`MAINTK`、`CONSTTK`、`INTTK`、`CHARTK`、`VOIDTK`、`IFTK`、`ELSETK`、`WHILETK`、`BREAKTK`、`CONTINUETK`、`RETURNTK`、`PRINTFTK`、`SWITCHTK`、`CASETK`、`DEFAULTTK`、`STATICTK`；
- 运算符/界符：`PLUS`、`MINU`、`MULT`、`DIV`、`MOD`、`LSS`、`LEQ`、`GRE`、`GEQ`、`EQL`、`NEQ`、`ASSIGN`、`SEMICN`、`COMMA`、`LPARENT`、`RPARENT`、`LBRACK`、`RBRACK`、`LBRACE`、`RBRACE`、`COLON`、`AND`、`OR`、`NOT`。

#### `KeywordTable` 与 `OperatorTable`

- 关键字：`readWord()` 扫描出完整单词后查 `KeywordTable.KEYWORDS`，命中就是关键字，否则 `IDENFR`。
- 运算符：`readOperator()` 先查双字符表 `TWO_CHAR`（`<= >= == != && ||`），再查 `SINGLE_OF_PAIR`（单独的 `&`/`|`，报 a 但仍生成 `AND`/`OR`），最后查单字符表 `ONE_CHAR`。

所以：

- 新增关键字：`TokenType` 加常量 + `KeywordTable.put("do", TokenType.DOTK)`；
- 新增运算符：`TokenType` 加常量 + `OperatorTable` 对应表加一行；
- **一般不用改 `Lexer` 本身**，除非新记号有新的扫描形态（十六进制、浮点数等）。

#### `Lexer`

`tokenize()` 是一个单趟循环：

```
跳过空白/换行/注释
字母/下划线 → readWord()
数字        → readNumber()
"..."       → readQuoted(STRCON)
'...'       → readQuoted(CHARCON)
其它        → readOperator()
仍不认识    → 报 a，pos++
```

行号：

- `\n` 使 `lineNum++`；
- 块注释里的 `\n` 也计数；
- 每个 token 记录当前 `lineNum`。

词法错误只有 a：

- 单独的 `&` / `|`：报 a，同时仍生成 `AND`/`OR`，避免语法分析崩掉；
- 未闭合字符串/字符、未闭合块注释、其它非法字符：防御性报 a（评测不覆盖）。

`Lexer` 还有一个输出缓冲 `output` 和对应的 `getOutput()`：每扫描出一个记号，就记录一行

```
类别码 原文
```

例如 `INTTK int`、`IDENFR a`、`INTCON 1`、`SEMICN ;`。它只记录 token，不记录空白、注释、非法字符，也没有 `Parser.output` 里的 `<非终结符>` 行。这样做的目的与 `Parser.output` 相同：方便做词法分析实验/调试时直接看扫描结果，而不影响真正的 `List<Token>` 返回值。

**小练习**：`int a = 1;` 会产生哪些 token？

答案：`INTTK "int"`、`IDENFR "a"`、`ASSIGN "="`、`INTCON "1"`、`SEMICN ";"`。

---

### 3.4 `sysy/parser/`：记号 → 语法树

#### 3.4.1 递归下降的心智模型

每个非终结符对应一个 `parseXxx()` 方法：

```
parseCompUnit()
  ├── parseDecl() / parseFuncDef() / parseMainFuncDef()
  ├── parseConstDecl() / parseVarDecl()
  ├── parseStmt()
  └── parseExp() → parseAddExp() → parseMulExp() → parseUnaryExp()
```

左递归产生式用循环消除，例如：

```java
// AddExp -> MulExp | AddExp ('+' | '-') MulExp
ASTNode node = new ASTNode(AstType.ADD_EXP);
node.addChild(parseMulExp());
while (check(PLUS) || check(MINU)) {
    next();
    node.addChild(parseMulExp());
}
```

运算符优先级由调用链保证：

```
Exp → AddExp → MulExp → UnaryExp → PrimaryExp
Cond → LOrExp → LAndExp → EqExp → RelExp → AddExp
```

#### 3.4.2 `ASTNode`：通用节点

`ASTNode` 不是“每个非终结符一个类”，而是一个带字段的通用节点：

```java
String nodeType;      // 节点类型，AstType 常量
String kind;          // 形态：语句种类/初值形态/case 种类
String declType;      // int / char / void
String name;          // 标识符
Token token;          // 定位/字面量
String formatStr;     // printf 的格式串
int endLine;          // Block 的 '}' 行号
boolean isConst, isStatic, isArray;
List<ASTNode> children;
```

两个容易混的字段：

- `nodeType` 回答“这是什么语法结构？”（`Stmt`、`Exp`、`VarDef`……）
- `kind` 回答“这个结构的哪一种形态？”（`assign`、`if`、`while`、`return`……）

例如，所有语句的 `nodeType` 都是 `Stmt`，靠 `kind` 区分具体语句。

`AstType` 集中定义所有节点类型和形态常量：

- 节点类型：`COMP_UNIT`、`DECL`、`CONST_DECL`、`VAR_DECL`、`FUNC_DEF`、`MAIN_FUNC_DEF`、`BLOCK`、`STMT`、`EXP`、`ADD_EXP`……
- `StmtKind`：`ASSIGN`、`IF`、`WHILE`、`SWITCH`、`BREAK`、`CONTINUE`、`RETURN`、`PRINTF`；
- `CaseKind`：`CASE`、`DEFAULT`；
- `InitKind`：`BRACE`、`STRING`。

#### 3.4.3 AST 的 children 约定

children 按产生式右部顺序存放。常用节点：

| 节点 | children |
|---|---|
| `CompUnit` | 若干 Decl / FuncDef / MainFuncDef |
| `ConstDecl` | BType，然后若干 ConstDef |
| `VarDecl` | BType，然后若干 VarDef |
| `ConstDef` / `VarDef` | 可选 ConstExp（数组长度）；ConstDef 后接 ConstInitVal（必有），VarDef 后接 InitVal（可选） |
| `FuncDef` | FuncType，可选 FuncFParams，Block |
| `MainFuncDef` | Block |
| `FuncFParam` | BType |
| `Block` | 若干 BlockItem |
| `Stmt` | 随 kind 变化，见下 |
| `CaseStmt` | case 的 Number（仅 case） + 若干 Stmt |
| `Exp` / `Cond` / `PrimaryExp` | 一个子表达式 |
| 二元表达式 | 若干操作数（`MulExp`、`AddExp`、`RelExp`、`EqExp`、`LAndExp`、`LOrExp`） |

`Stmt` 的 children：

| kind | children |
|---|---|
| `ASSIGN` | LVal, Exp |
| `IF` | Cond, then-Stmt, 可选 else-Stmt |
| `WHILE` | Cond, body-Stmt |
| `SWITCH` | Exp, 若干 CaseStmt |
| `BREAK` / `CONTINUE` | 无 |
| `RETURN` | 可选 Exp |
| `PRINTF` | 若干 Exp；格式串在 `formatStr` |
| `null`（Block 或 `[Exp];`） | Block 或 Exp |

**注意**：二元表达式节点用 `opTokens` 保存相邻操作数之间的运算符
（例：`AddExp` 的 children = `[a, b, c]`、`opTokens = [+, -]`），`IrBuilder` 靠它生成
正确的 IR。新增一个**二元运算符**时，务必在 `parseXxxExp` 里把运算符 token 记录到
`node.opTokens`，否则代码生成阶段会丢失运算符。

#### 3.4.4 `Parser` 的状态与辅助方法

```java
List<Token> tokens;          // 输入
int pos;                     // 当前 token 下标
Diagnostics diagnostics;     // 报错
List<String> output;         // 早期语法实验的打印缓冲：token 行 + <非终结符> 行，当前只用于调试
```

| 方法 | 作用 |
|---|---|
| `peek()` | 看当前 token（不前进） |
| `next()` | 取当前 token 并前进 |
| `check(type)` | 当前 token 是否某类型 |
| `checkNext(type)` | 下一个 token 是否某类型 |
| `expect(type, code)` | 是则消费，否则报错并返回 null（**不消费**） |
| `addError(code)` | 按当前 token 行号报错 |
| `canStartExp()` | 当前 token 能否开启一个表达式 |
| `curLine()` / `prevLine()` | 当前/前一个 token 的行号 |

#### 3.4.5 错误恢复（重要）

文法说明保证“每一行最多一个错误”，而平台对多报/错报每个扣 10%。所以解析器的恢复策略是刻意设计的：

1. **`expect` 失败不消费当前 token**；否则会把后面的 `}`、`;` 当成别的东西吃掉，产生连锁错误。
2. **可选成分先判断首 token**：
   ```java
   if (!check(SEMICN) && canStartExp()) {
       node.addChild(parseExp());
   }
   expect(SEMICN, MISSING_SEMICN);
   ```
   不能直接 `parseExp()`，否则 `return` 缺分号时会把 `}` 当表达式。
3. **赋值 vs 表达式语句的试探**：`Stmt` 以 Ident 开头时，先按 `LVal = Exp` 试；如果没有 `=`，回滚位置、输出和试探期间报的解析错误，再按表达式语句解析。
4. **进度保护**：`CompUnit`、`Block`、`CaseStmt` 的循环中，如果一轮没有前进，就报一个兜底错误并消费一个 token，防止死循环。
5. **不追求修复语法树**：目标是报对一条错误并继续到下一行/下一项，而不是构造完美的树。

新增文法时，必须自己保证它不会破坏这些规则（见第 9 章）。

#### 3.4.6 `parseStmt` 的分派

`parseStmt` 是新增语句最常改的地方。它的结构是：

```java
if (check(LBRACE)) { ... }
else if (check(IFTK)) { ... }
else if (check(WHILETK)) { ... }
else if (check(SWITCHTK)) { ... }
else if (check(BREAKTK)) { ... }
else if (check(CONTINUETK)) { ... }
else if (check(RETURNTK)) { ... }
else if (check(PRINTFTK)) { ... }
else {
    // 先按 LVal '=' Exp ';' 试，再回退为表达式语句
}
```

新增语句通常在这个 if-else 链里加一个分支，例如 `do-while` 加在 `WHILETK` 附近（见第 6 章）。

#### 3.4.7 文法 → 方法速查

| 文法 | Parser 方法 |
|---|---|
| CompUnit | `parseCompUnit` |
| Decl | `parseDecl` |
| ConstDecl | `parseConstDecl` |
| VarDecl | `parseVarDecl` |
| ConstDef / VarDef | `parseConstDef` / `parseVarDef` |
| ConstInitVal / InitVal | `parseConstInitVal` / `parseInitVal` |
| FuncDef | `parseFuncDef` |
| MainFuncDef | `parseMainFuncDef` |
| FuncFParams / FuncFParam | `parseFuncFParams` / `parseFuncFParam` |
| Block / BlockItem | `parseBlock` / `parseBlockItem` |
| Stmt | `parseStmt` |
| CaseStmt | `parseCaseStmt` |
| Exp / Cond / ConstExp | `parseExp` / `parseCond` / `parseConstExp` |
| LVal / PrimaryExp / Number | `parseLVal` / `parsePrimaryExp` / `parseNumber` |
| UnaryExp / UnaryOp | `parseUnaryExp` / `parseUnaryOp` |
| FuncRParams | `parseFuncRParams` |
| MulExp / AddExp / RelExp / EqExp / LAndExp / LOrExp | 同名 `parseXxxExp` |

---

### 3.5 `sysy/semantic/`：语法树 → 符号表 + 检查

#### 3.5.1 `Symbol`

表示一个名字的声明信息：

```java
name, lineNum, scopeId
baseType          // int / char
isConst, isStatic, isArray, isFunc
returnType        // 函数返回类型
paramTypes        // 函数形参类型列表
```

`typeName()` 负责拼 `symbol.txt` 的类型名：

| 声明 | 输出 |
|---|---|
| `int` / `char` | `Int` / `Char` |
| `const int` / `const char` | `ConstInt` / `ConstChar` |
| `static int` / `static char` | `StaticInt` / `StaticChar` |
| `int[]` / `char[]` | `IntArray` / `CharArray` |
| `const int[]` / `const char[]` | `ConstIntArray` / `ConstCharArray` |
| `static int[]` / `static char[]` | `StaticIntArray` / `StaticCharArray` |
| `int f()` / `char f()` / `void f()` | `IntFunc` / `CharFunc` / `VoidFunc` |

`valueType()` 返回语义检查用的 `int`/`char`/`int[]`/`char[]`；`elementType()` 返回数组元素类型。

#### 3.5.2 `SymbolTable`

栈式分层作用域：

- 全局作用域编号 = 1；
- 每进入一个函数体/语句块，`enterScope()` 分配一个新编号（递增，不回收）；
- 退出时 `exitScope()` 弹出；
- `lookupLocal(name)` 只看当前层，用于 b 类重定义；
- `lookup(name)` 由内向外查找，内层遮蔽外层，用于 c/e 类；
- `insert(s)` 插入当前层，同层同名失败；
- `allSymbols` 按声明顺序保留所有成功插入的符号，`getSortedSymbols()` 按 `scopeId` 稳定排序后输出。

作用域规则：

- 全局声明从声明处到文件结尾可见；
- 函数形参与函数体**顶层**声明同一作用域；
- 嵌套 `Block` 才进入新作用域；
- 局部变量可以遮蔽外层同名变量，但同一 `Block` 内不能重名；
- 不同作用域下变量名可以与函数名相同。

#### 3.5.3 `SemanticAnalyzer` 的遍历

`analyze(CompUnit)` 按源码顺序：

1. 遇到 `Decl`：处理全局 ConstDecl/VarDecl；
2. 遇到 `FuncDef`：`analyzeFuncDef`；
3. 遇到 `MainFuncDef`：`analyzeMainFuncDef`。

`analyzeDef` 的顺序非常关键：

1. 检查同作用域重定义（b）；
2. 分析数组长度表达式内部的名字（c）和类型（e）；
3. 检查初值类型/常量性（e）；
4. **最后**才插入符号表。

这样 `int a = a;` 的右值指向外层 `a`，而不是刚声明的自己。

#### 3.5.4 语句与表达式检查

- `analyzeStmt` 按 `stmt.kind` 分派；
- `analyzeExp` 返回表达式的**取值类型**（`int`/`char`/`int[]`/`char[]`/`void`），无法判断时返回 `null`（不再重复报错）；
- `checkLVal(lval, asTarget)` 检查左值：未定义（c）、函数/变量误用（e）、const 赋值（h）、数组整体赋值（e）、下标类型（e）；
- `analyzeCall` 检查函数调用：未定义（c）、参数个数（d）、参数类型（e）、函数/变量误用（e）；
- `analyzeBinary` 检查二元运算：类型一致、操作数必须是基本类型；
- `constExpType` 判断常量表达式并返回类型（数组长度、常量初值、全局初值）；
- `checkCond` 检查条件必须是 `int`/`char`；
- `analyzePrintf` 检查格式符个数（l）和类型（e）；
- `analyzeSwitch` 检查 case 重复/多个 default（n）和 case 类型（e）。

上下文状态：

```java
loopDepth      // 当前 while 层数（break/continue 的 m 错误）
switchDepth    // 当前 switch 层数（break 的 m 错误）
curFuncRet     // 当前函数返回类型（f/e 错误）
```

#### 3.5.5 错误码速查

| 码 | 含义 | 典型触发 |
|---|---|---|
| a | 非法符号 | 单独的 `&` / 竖线 |
| b | 名字重定义 | 同一作用域重复声明、形参重名 |
| c | 未定义名字 | 使用未声明变量/函数 |
| d | 参数个数不匹配 | `f(1,2)` 但 `f` 只有一个参数 |
| e | 类型不匹配 | 混合运算、赋值、传参、返回值、下标不是 int、函数/变量误用等 |
| f | return 与返回类型不匹配 | void 函数 `return 1;`，或 int 函数 `return;` |
| g | 有返回值函数缺 return | 函数体最后一条不是 return |
| h | 修改常量 | `const int a=1; a=2;` |
| i | 缺分号 | 缺 `;` |
| j | 缺右括号 | 缺 `)`（以及部分函数头部结构错误） |
| k | 缺右中括号 | 缺 `]` |
| l | printf 格式符数量不匹配 | `printf("%d");` |
| m | 非循环块中的 break/continue | 在 while/switch 外使用 |
| n | switch case 重复/多个 default | 重复 `case 1:` / 两个 `default` |

#### 3.5.6 符号表输出

`symbol.txt` 的每一行：

```
作用域编号 名字 类型
```

例如：

```
1 g Int
1 f IntFunc
2 x Int
2 y Int
3 y Int
```

- 全局符号（变量/常量/函数）在作用域 1；
- 函数形参和函数体顶层声明在函数作用域（下一个编号）；
- 嵌套 `Block` 再分配新编号；
- `main` 当前不插入符号表，所以不会出现在输出里；
- 库函数（`get_int` 等）不进入符号表。

---

### 3.6 `tools/`：构建与测试

#### `make_submission.py`

平台要求所有 `.java` 平铺、无 `package`。脚本做：

1. 收集 `Compiler.java` + `sysy/**/*.java`；
2. 删除 `package` 声明与 `import sysy.*`；
3. 复制 `config.json`、`testfile.txt`；
4. `javac` 编译；
5. 跑样例，确认产出；
6. `--zip` 可选打包。

**改完代码后要重新跑**：

```bash
python tools/make_submission.py
```

不要直接上传工程目录（里面有 `package`）。

#### `mutation_sweep.py`

错误恢复回归扫描：

- 对 `tools/samples/*.sy` 逐个删除 `;`、`)`、`]`、`&|` 的一半；
- 期望“恰好一条错误，行号和错误码正确”；
- 跳过“任何编译器都判不出来”的情况（下一行行首是 `;`、删除整行空语句）。

```bash
python tools/mutation_sweep.py
python tools/mutation_sweep.py tools/samples/你的样例.sy
```

它测的是**错误恢复不连锁**，不是所有语法；新增文法后要补充自己的错误用例。

#### `samples/*.sy`

放**正确**的样例程序（mutation sweep 会删字符，程序本身必须合法）。新增文法后，建议加一个覆盖新语法的正确样例。

#### `run_codegen_tests.py` / `run_llvm_jit_tests.py`

代码生成的端到端回归，与前端回归是两套东西：

```bash
python tools/run_codegen_tests.py             # 81 例：LLVM 校验 + MARS 运行 + 期望输出比对
python tools/run_codegen_tests.py --opt-diff  # 追加要求 -O0 / -O1 程序输出一致
python tools/run_llvm_jit_tests.py            # 18 例：LLVM IR 交给 llvmlite 直接执行
```

- 前者需要 `tools/mars/Mars4_5.jar`（不在仓库内，自行下载）；它先用 `llvm-as` 校验文本合法性，再在 MARS 上跑 MIPS 比对输出；
- 后者需要 Python 的 `llvmlite`，作用是把“IR 语义是否正确”和“MIPS 后端是否正确”分开定位——IR 过了但 MIPS 不过，问题就在后端。

#### `config.json`

告诉平台“用什么语言实现、目标代码是什么”：

```json
{
  "programmingLanguage": "Java",
  "objectCode": "MIPS"
}
```

提交时原样带上。当前代码生成作业选择 MIPS 方向（中间代码使用 LLVM IR，
目标代码为 MIPS）；若课程阶段切换目标，改这里并同步提交目录。

---

### 3.7 `sysy/ir/`、`sysy/opt/`、`sysy/codegen/`：中端与后端

这三个包是前端之后的一整条链路，本文只给地图，不展开细节——展开会变成另一本设计文档：

```
带语义标注的 AST
      │
      ▼
  IrBuilder ─────────► IrModule（LLVM 风格内存 IR，16 个类）
      │                    │
      │                    ├─ Optimizer（可关，默认 O0）→ ConstantFoldingPass
      │                    ├─ IrVerifier（不重名/入口块/形参索引/alloca 位置/初始化长度）
      │                    │
      │                    ├─ LlvmEmitter ──► llvm_ir.txt
      │                    └─ MipsEmitter ──► mips.txt
      │
      └─ ConstEvaluator：数组长度、全局初值、case 值
```

| 包 | 关键类 | 一句话职责 |
|---|---|---|
| `sysy/ir/` | `IrBuilder`（955 行） | 按节点类型分派，把 AST 降低成 IR 指令序列 |
| `sysy/ir/` | `ConstEvaluator`（253 行） | 编译期常量求值，供数组长度与初值使用 |
| `sysy/ir/` | `IrVerifier`（198 行） | 代码生成前的结构自检，把错误挡在下游之前 |
| `sysy/opt/` | `IrPass` / `Optimizer` / `ConstantFoldingPass` | 可插拔 pass 框架，当前只装常量折叠 |
| `sysy/codegen/` | `LlvmEmitter`（214 行） | IR → LLVM IR 文本，类型化指针 |
| `sysy/codegen/` | `MipsEmitter`（423 行） | IR → MIPS 汇编，MARS 系统调用完成 I/O |

**要深入时读这两份：**

- `AST_TO_IR.md`：从“AST 上到底有什么”讲到语句/表达式/短路/printf 的逐段 lowering，末尾附 AST 节点 → 方法对照表和完整走查；
- `CODEGEN_ARCHITECTURE.md`：IR 设计、`IrVerifier` 的五项检查、两个后端的映射规则、优化框架、驱动接入与验证方式。

**两个最容易踩的点：**

1. **新增语句只改 `IrBuilder` 通常就够**，两个 emitter 是按 IR 指令类型分派的，不认 AST 语句形态。只有引入新 IR 指令时才需要动 emitter 和 `IrVerifier`。
2. **改了前端标注就要重跑 `--opt-diff`**：`IrBuilder` 依赖语义阶段的 `opTokens` / `symbol` 标注，标注漏了不会报错，只会生成语义不对的 IR，靠 `-O0/-O1` 输出一致才能发现。

---

## 4. 跟着一个程序走一遍

### 4.1 输入

```c
int main() {
    int a = 1;
    return a + 2;
}
```

### 4.2 词法

```
INTTK    "int"    行 1
MAINTK   "main"   行 1
LPARENT  "("      行 1
RPARENT  ")"      行 1
LBRACE   "{"      行 1
INTTK    "int"    行 2
IDENFR   "a"      行 2
ASSIGN   "="      行 2
INTCON   "1"      行 2
SEMICN   ";"      行 2
RETURNTK "return" 行 3
IDENFR   "a"      行 3
PLUS     "+"      行 3
INTCON   "2"      行 3
SEMICN   ";"      行 3
RBRACE   "}"      行 4
```

### 4.3 语法树（简化）

```
CompUnit
└── MainFuncDef
    └── Block
        ├── BlockItem
        │   └── Decl
        │       └── VarDecl
        │           ├── BType (int)
        │           └── VarDef (name=a)
        │               └── InitVal
        │                   └── Exp
        │                       └── AddExp
        │                           └── MulExp
        │                               └── UnaryExp
        │                                   └── PrimaryExp
        │                                       └── Number (1)
        └── BlockItem
            └── Stmt (kind=return)
                └── Exp
                    └── AddExp (a + 2)
                        ├── MulExp → UnaryExp → PrimaryExp → LVal (a)
                        └── MulExp → UnaryExp → PrimaryExp → Number (2)
```

> 注意：`AddExp` 的操作数在 `children`，运算符 `+` 在 `opTokens` 里（两者按顺序对应）；
> 树形注释里的 `AddExp (a + 2)` 是为了阅读，不是 AST 字段。

### 4.4 语义

1. 全局作用域编号 1，没有全局符号；
2. `analyzeMainFuncDef` 进入新作用域，编号 2；
3. `int a = 1;`：
   - `analyzeDef` 检查重定义；
   - 初值 `1` 类型 int，与声明 int 一致；
   - 插入符号 `a`，scopeId=2，类型 int；
4. `return a + 2;`：
   - `return` 的表达式 `a + 2` 类型 int；
   - `curFuncRet` 是 int，匹配；
5. 函数末尾是 return，不报 g；
6. 无错误。

### 4.5 输出

`symbol.txt`：

```
2 a Int
```

注意：

- `main` 不在符号表，所以没有 `1 main ...`；
- `a` 在函数作用域 2，不是全局作用域 1；
- 没有 `error.txt`。

### 4.6 换一个会报错的程序

```c
int main() {
    int a = 1;
    a = 'c';
    return 0;
}
```

`a` 是 int，`'c'` 是 char，不做隐式转换，赋值报 e，行号 3：

`error.txt`：

```
3 e
```

不会输出 `symbol.txt`。

### 4.7 再看一个作用域例子

```c
int main() {
    int a = 0;
    { int a = 1; }
    return a;
}
```

`symbol.txt`：

```
2 a Int
3 a Int
```

- 外层 `a` 在 main 作用域 2；
- 内层 `a` 在嵌套 Block 作用域 3；
- 内层遮蔽外层，但两者都保留在符号表里。

### 4.8 同一个程序的 IR 与 MIPS

前端通过后，`IrBuilder` 把同一棵 AST 降成内存 IR，两个 emitter 再各出一份文本。以 4.1 那个程序为例（`int a = 1; return a + 2;`）：

`llvm_ir.txt`：

```llvm
define i32 @main() {
entry:
  %a.2 = alloca i32
  store i32 1, i32* %a.2
  %t0 = load i32, i32* %a.2
  %t1 = add i32 %t0, 2
  ret i32 %t1
}
```

`mips.txt`（节选，完整版含 `.data`/运行时库声明）：

```mips
main:
  addiu $sp, $sp, -24
  sw $ra, 20($sp)
  sw $fp, 16($sp)
  move $fp, $sp
  li $t0, 1
  addiu $t1, $sp, 0
  sw $t0, 0($t1)          # a = 1，变量占栈槽
  addiu $t1, $sp, 0
  lw $t0, 0($t1)
  sw $t0, 4($sp)          # %t0 = load a，临时值也占栈槽
  lw $t0, 4($sp)
  li $t1, 2
  addu $t2, $t0, $t1
  sw $t2, 8($sp)          # %t1 = %t0 + 2
  lw $v0, 8($sp)
  move $a0, $v0
  li $v0, 17
  syscall                 # exit2：带返回值退出
```

对照着看能确认三件事：

1. **变量和临时值都是栈槽**——没有寄存器分配，每个 `%tN` 都有独立的 `sw`/`lw`。这是 `DESIGN.md` 里明确的取舍：先保证正确，寄存器分配是后续优化。
2. **IR 层的编号有规律**：`%a.2` 的 `.2` 是作用域号（与 `symbol.txt` 的第 2 作用域对应），`%t0`/`%t1` 按发射顺序递增——这正是“输出确定性”要求的固定编号。
3. **两份目标都来自同一份 IR**，MIPS 不回头解析 `llvm_ir.txt`，所以改后端不会影响 LLVM 输出。

---

## 5. 新增文法的总流程

### 5.1 先画清楚三件事

在改代码之前，先用纸/注释写清楚：

1. **产生式**：新语法长什么样？例如 `Stmt → 'do' Stmt 'while' '(' Cond ')' ';'`。
2. **AST 形状**：用哪个 `AstType` 节点？children 顺序是什么？需要 `kind` 吗？需要新字段吗？
3. **语义规则**：需要检查什么？对应哪个错误码？行号取哪里？会不会影响作用域/循环/switch/函数返回？

这三件事没想清楚就改代码，通常会在“语义漏检查”或“错误恢复连锁”上返工。

### 5.2 改动顺序（从底到顶）

按依赖顺序改，**每改完一层就编译/跑一次**：

```
1. TokenType            （如果是新终结符）
2. KeywordTable / OperatorTable
3. AstType              （如果是新节点/新形态）
4. Parser               （新 parse 方法或 parseStmt 分支）
5. SemanticAnalyzer     （新检查分支）
6. ErrorCode            （如果需要新错误码）
7. Symbol / TypeName    （如果引入新类型/新声明信息）
8. 测试样例 + 回归
```

### 5.3 “我要加什么” → “改哪些文件”

| 想加的东西 | 主要改动 |
|---|---|
| 新关键字语句（如 `do-while`） | `TokenType`、`KeywordTable`、`AstType`、`Parser`、`SemanticAnalyzer` |
| 新运算符（如 `+=`） | `TokenType`、`OperatorTable`、`AstType`、`Parser`、`SemanticAnalyzer` |
| 新二元表达式运算符 | 同上 + **记录运算符 token**（`DESIGN.md` 6.11.1） |
| 新声明形式 | `AstType`、`Parser.parseDecl/parseBlockItem/parseCompUnit`、`SemanticAnalyzer`、`Symbol` |
| 新基本类型 | `TokenType`、`KeywordTable`、`Parser.parseBType/parseFuncType`（以及 `isFuncDef` 的首 token 判断）、`TypeName`、`Symbol`、语义检查、`symbol.txt` 类型名 |
| 新字面量 | `TokenType`、`Lexer`（如果需要新扫描形态）、`Parser`、`SemanticAnalyzer` |
| 新错误类别 | `ErrorCode` + 报错点 + 测试 |

### 5.4 一个重要的现实

当前阶段**没有 IR/代码生成**，所以：

- 正确的程序只输出 `symbol.txt`，不会显示语句本身；
- 新增一条语句后，可能“看不出效果”，因为输出里没有语句；
- 验证新文法主要靠：
  1. 用一个包含声明的样例，确认 `symbol.txt` 里有预期符号；
  2. 用错误样例，确认 `error.txt` 的行号/错误码；
  3. 用 `mutation_sweep.py` 删除新语句里的 `;`/`)`/`]`，确认报错正确；
  4. 临时加 AST 打印（见 10.3）或断点调试。

---

## 6. 实战一：新增 `do { ... } while (cond);`

### 6.1 目标文法

```
Stmt → 'do' Stmt 'while' '(' Cond ')' ';'
```

语义：

- 先执行一次 body；
- 然后判断 cond，为真则重复 body；
- body 内 `break` 退出，`continue` 跳到条件判断；
- cond 必须是 `int`/`char`。

### 6.2 第 1 步：新关键字

`TokenType` 加：

```java
public static final String DOTK = "DOTK";
```

`KeywordTable` 加：

```java
KEYWORDS.put("do", TokenType.DOTK);
```

词法器不用改：`readWord()` 会自动把 `do` 识别成关键字。

### 6.3 第 2 步：新语句形态

`AstType.StmtKind` 加：

```java
public static final String DO_WHILE = "do_while";
```

### 6.4 第 3 步：Parser

在 `parseStmt` 的 if-else 链里加一个分支（放在 `WHILETK` 附近）：

```java
} else if (check(TokenType.DOTK)) {
    node.kind = AstType.StmtKind.DO_WHILE;
    node.token = next();                       // 'do'
    node.addChild(parseStmt());                // body
    expect(TokenType.WHILETK, ErrorCode.MISSING_RPARENT);
    expect(TokenType.LPARENT, ErrorCode.MISSING_RPARENT);
    node.addChild(parseCond());
    expect(TokenType.RPARENT, ErrorCode.MISSING_RPARENT);
    expect(TokenType.SEMICN, ErrorCode.MISSING_SEMICN);
}
```

说明：

- `parseStmt()` 解析 body；body 可以是一个 Block，Block 里可以声明变量；
- `parseCond()` 解析 `Cond`（不是 `Exp`）；
- 最后的 `;` 用 i 类错误；
- 官方错误表没有 `do-while`，所以缺 `while`/`(`/`)` 用 j 兜底；如果课程给了新错误表，按新表改。
- 上面的写法面向**正确程序**。如果还要精确处理错误程序，注意 `expect(WHILETK)` 失败后不要继续硬解析（见第 9 章）。

### 6.5 第 4 步：语义分析

在 `analyzeStmt` 里加分支：

```java
if (AstType.StmtKind.DO_WHILE.equals(kind)) {
    ASTNode body = null, cond = null;
    for (ASTNode c : stmt.children) {
        if (AstType.STMT.equals(c.nodeType) && body == null) body = c;
        else if (AstType.COND.equals(c.nodeType) && cond == null) cond = c;
    }
    if (body != null) {
        loopDepth++;                 // body 内允许 break/continue
        analyzeStmt(body);
        loopDepth--;
    }
    if (cond != null) checkCond(cond);
    return;
}
```

顺序：

- 先分析 body，再分析 cond（与源码顺序一致，行号更自然）；
- `loopDepth++` 只包住 body；cond 是表达式，不会出现 break/continue；
- `break` 的合法上下文由 loopDepth 提供；`continue` 也一样。

### 6.6 第 5 步：测试

正确样例（放到 `tools/samples/` 或临时目录）：

```c
int main() {
    int i = 0;
    int s = 0;
    do {
        s = s + i;
        i = i + 1;
    } while (i < 3);
    return s;
}
```

当前阶段验证：

- 无错误（不生成 `error.txt`）；
- `symbol.txt` 应包含 `i`、`s` 两个 int（在 main 作用域）；
- 用 `mutation_sweep.py` 跑这个样例，删除 `while (i < 3);` 的 `;`、`(i < 3)` 的 `)`，确认报 i/j 且只有一条；
- 也可以临时加 AST 打印，确认 `Stmt kind=do_while` 的 children 是 [body, cond]。

错误样例：

```c
int main() {
    do { } while (1)   // 缺 ;
    return 0;
}
```

期望报 i（行号是 `)` 所在行）。如果报出多条错误，说明错误恢复需要调整。

### 6.7 第 6 步：IR 生成（已实现，供新增文法参考）

新增的语句/表达式要在 `IrBuilder.genStmt` / `genExpr` 里加 lowering 分支；下面是一个
`while` 的生成形状示例。

```
bodyBB:   <body>; br condBB
condBB:   genCond(cond, bodyBB, endBB)
endBB:
```

- `break` → endBB；
- `continue` → condBB；
- 压栈顺序：循环的 break 目标 = endBB，continue 目标 = condBB；
- 注意 do-while 是先执行 body 再判断条件，和 while 的 CFG 形状不同。

---

## 7. 实战二：新增 `+=`

### 7.1 目标文法

```
Stmt → LVal '+=' Exp ';'
```

语义等价于：

```
LVal = LVal + Exp;
```

但左值地址只求一次；类型规则与赋值一致。

### 7.2 第 1 步：新运算符

`TokenType` 加：

```java
public static final String ASSIGN_PLUS = "ASSIGN_PLUS";
```

`OperatorTable.TWO_CHAR` 加：

```java
TWO_CHAR.put("+=", TokenType.ASSIGN_PLUS);
```

注意：

- 双字符表先于单字符表匹配，所以 `+=` 不会被拆成 `+` 和 `=`；
- 单字符 `+` 仍然正常。

### 7.3 第 2 步：新语句形态

`AstType.StmtKind` 加：

```java
public static final String ASSIGN_ADD = "assign_add";
```

### 7.4 第 3 步：Parser

当前 `parseStmt` 的赋值试探只认 `ASSIGN`。改成同时认 `ASSIGN_PLUS`：

```java
ASTNode lval = parseLVal();
if (check(TokenType.ASSIGN) || check(TokenType.ASSIGN_PLUS)) {
    boolean isPlusAssign = check(TokenType.ASSIGN_PLUS);
    next();
    node.kind = isPlusAssign
            ? AstType.StmtKind.ASSIGN_ADD
            : AstType.StmtKind.ASSIGN;
    node.addChild(lval);
    node.addChild(parseExp());
    expect(TokenType.SEMICN, ErrorCode.MISSING_SEMICN);
} else {
    // 原有的“回退成表达式语句”逻辑
}
```

- 运算符 token 已经通过 `next()` 消费；需要在节点上记录 `isPlusAssign` 或运算符 token（例如 `node.opToken`），并在 `IrBuilder.genStmt` 的赋值分支里生成“load + add + store”，否则 IR 只会看到 `=`；
- 这里用 `StmtKind` 区分，也可以复用 `ASSIGN` + 一个 `op` 字段，二选一，保持一致即可。

### 7.5 第 4 步：语义分析

把原来的 `ASSIGN` 分支扩展为：

```java
if (AstType.StmtKind.ASSIGN.equals(kind)
        || AstType.StmtKind.ASSIGN_ADD.equals(kind)) {
    ASTNode lval = null, exp = null;
    for (ASTNode c : stmt.children) {
        if (AstType.L_VAL.equals(c.nodeType) && lval == null) lval = c;
        else if (AstType.EXP.equals(c.nodeType) && exp == null) exp = c;
    }
    if (lval == null) return;
    String lt = checkLVal(lval, true);       // 会检查 const（h）、数组整体（e）、下标（e）
    String rt = analyzeExp(exp);
    if (lt != null && rt != null && !lt.equals(rt)) {
        err(firstLine(lval), ErrorCode.TYPE_MISMATCH);
    }
    return;
}
```

检查点：

- `const int a = 1; a += 2;` → `checkLVal(..., true)` 报 h；
- `int a[3]; a += 1;` → 数组整体不能作为赋值目标，报 e；
- `int a; a += 'c';` → char 与 int 不匹配，报 e；
- `char c; c += 'a';` → char += char，合法（结果按 char 回绕）；
- `char c; c += 1;` → 不合法（没有隐式转换），报 e；
- 下标 `a[i] += 1`：`checkLVal` 会检查 `i` 必须是 int。

### 7.6 第 5 步：测试

正确：

```c
int main() {
    int a = 1;
    a += 2;
    return a;
}
```

错误：

```c
int main() {
    const int a = 1;
    a += 2;          // h
    return 0;
}
```

```c
int main() {
    int a = 1;
    a += 'c';        // e
    return 0;
}
```

### 7.7 第 6 步：IR 生成（已实现）

`a += b` 应降低为（`IrBuilder` 的 `genStmt` 中按 `StmtKind` 分派）：

```
addr = genAddr(a)       // 左值地址只求一次
old  = load addr
rhs  = genExpr(b)
sum  = add old, rhs     // char 用 i8，int 用 i32
store sum, addr
```

如果左值是 `arr[i]`，`addr` 的计算会把 `i` 求值一次；不要分别求两次地址，否则 `i` 有副作用时会出错（当前 SysY 没有 `++`，但函数调用仍可能有副作用）。

### 7.8 如果新增的是“二元表达式运算符”

例如 `**`：

- `TokenType` + `OperatorTable`；
- 在对应优先级的 `parseXxxExp` 里识别；
- **必须把运算符 token 记录到 AST**（当前 Parser 不保存二元运算符；见 `DESIGN.md` 6.11.1）；
- `SemanticAnalyzer` 检查操作数类型/结果类型；
- 以后 IR 再映射到具体指令。

`+=` 是语句级运算符，不涉及二元表达式的 `opTokens` 问题；两者不要混淆。

---

## 8. 语义检查怎么写

### 8.1 先找“挂载点”

| 新东西 | 挂在哪里 |
|---|---|
| 新语句 | `analyzeStmt` 的 if 链 |
| 新表达式 | `analyzeExp`（或 `analyzeUnaryExp`） |
| 新声明 | `analyzeDef` / `analyzeConstDecl` / `analyzeVarDecl` |
| 新类型 | `TypeName`、`Symbol.typeName()`、`Symbol.valueType()`、`types` 相关分支 |
| 新函数调用规则 | `analyzeCall` |
| 新左值规则 | `checkLVal` |
| 新常量表达式规则 | `constExpType`（以及将来的 `ConstEvaluator`） |

### 8.2 常用工具

| 工具 | 用途 |
|---|---|
| `err(line, ErrorCode.X)` | 报语义错误；同一行只留第一条 |
| `firstLine(node)` | 取子树最左 token 行号 |
| `analyzeExp(node)` | 返回表达式类型；`null` 表示未知/已报错 |
| `checkLVal(lval, asTarget)` | 检查左值并返回类型 |
| `checkCond(cond)` | 条件必须是 int/char |
| `analyzeStmt(stmt)` | 递归分析语句 |
| `symtab.lookup(name)` | 由内向外查找 |
| `symtab.lookupLocal(name)` | 只看当前作用域（b） |
| `symtab.insert(symbol)` | 插入当前作用域 |
| `symtab.enterScope()` / `exitScope()` | 进入/退出作用域 |
| `constExpType(node)` | 判断常量表达式并返回类型 |

### 8.3 类型规则（必须记住）

- 只有 5 种取值类型：`int`、`char`、`int[]`、`char[]`、`void`；
- **没有隐式转换**：int/char 混合运算、赋值、传参、返回都报 e；
- 显式转换 `(int)` / `(char)` 才能改类型；
- 数组下标必须是 int；
- 非数组不能下标；
- 数组必须下标到元素才能赋值；
- 条件必须是 int/char，不能是数组/void；
- 函数实参必须与形参完全一致；
- `printf`：`%d` int、`%c` char、`%s` char[]；
- `switch` 的 case 类型必须与 switch 表达式一致；
- 逻辑 `!`/`&&`/`||` 的结果是 int（0/1）；
- char 是无符号 8 位，运算按模 256 回绕。

### 8.4 报错的行号

- 缺 `;`/`)`/`]`：报缺失符号前一个记号的行（Parser 的 `prevLine()`）；
- 语义错误：报相关标识符/关键字/`return`/`}` 的行（`firstLine` 或节点自带 token）；
- g：报函数体结尾 `}` 的行；
- 行号未知（≤0）的语义错误会被 `addSemantic` 丢弃，避免输出 `0 e`。

### 8.5 上下文状态

新增语句/表达式时，想一想：

- 它在循环里吗？需要 `loopDepth++` 吗？
- 它在 switch 里吗？`break` 是否合法？需要 `switchDepth++` 吗？
- 它在函数里吗？`curFuncRet` 是什么？`return` 检查是否受影响？
- 它引入新作用域吗？需要 `enterScope/exitScope` 吗？
- 它引入新符号吗？应该在什么时机 `insert`？

### 8.6 错误码怎么选

- 优先用官方错误表里已有的码；
- 缺分隔符：i/j/k；
- 类型问题：e；
- 常量被修改：h；
- 函数参数个数：d；
- 返回不匹配：f；
- 缺 return：g；
- break/continue 上下文：m；
- switch 重复：n；
- 如果新文法不在官方错误表中，**先确认课程是否要求错误处理**；不要为了“看起来完整”而发明新字母，平台输出格式只认 a–n 的语义。

---

## 9. 错误恢复与行号（新增文法时必须看）

### 9.1 三条铁律

1. **`expect` 失败不消费当前 token。**
2. **可选表达式/参数先判断首 token 能否开启它**（`canStartExp()`、`check(INTTK)||check(CHARTK)` 等）。
3. **一轮解析至少要前进一个 token**，否则报兜底错误并 `next()`。

违反任意一条，都可能把后面的 `}`、`;`、`)` 吃掉，产生几十条连锁错误，直接触发“多报扣 10%”。

### 9.2 一个安全的 parse 方法模板

```java
private ASTNode parseSomething() {
    ASTNode node = new ASTNode(AstType.SOMETHING);

    if (!check(TokenType.START)) {
        addError(ErrorCode.MISSING_RPARENT);  // 选一个兜底码
        return node;                          // 不消费，交给上层
    }
    next();

    // 可选部分：先看首 token
    if (canStartExp()) {
        node.addChild(parseExp());
    }

    // 必需结束符：失败只报错，不消费
    expect(TokenType.END, ErrorCode.MISSING_RPARENT);
    return node;
}
```

### 9.3 新增语句的检查清单

- [ ] 这个语句的首 token 是否唯一？会不会和赋值/表达式语句冲突？
- [ ] 语句体用 `parseStmt()` 还是 `parseBlock()`？要不要允许声明？
- [ ] 有没有可选表达式？用 `canStartExp()` 守卫。
- [ ] 结束符用哪个错误码？行号是否是 `prevLine()`？
- [ ] 失败后是否会继续解析导致第二条错误？需要提前 `return` 吗？
- [ ] 语义分析是否覆盖了这个 `kind`？不覆盖会“静默通过”。
- [ ] `break`/`continue`/`return` 的上下文是否正确？
- [ ] 是否引入新作用域？是否需要 `enterScope/exitScope`？
- [ ] 是否引入新符号？插入时机是否正确？

### 9.4 用 mutation sweep 验证

`mutation_sweep.py` 会删除 `;`、`)`、`]`、`&|` 的一半。新增语句里通常包含这些符号：

- 删除 `;` 应报 i；
- 删除 `)` 应报 j；
- 删除 `]` 应报 k；
- 删除 `&`/`|` 的一半应报 a。

如果你的新语法含有这些符号，把它加进 `tools/samples/`，跑：

```bash
python tools/mutation_sweep.py tools/samples/your_feature.sy
```

期望“恰好一条错误，行号/码正确”。如果报多条，说明恢复逻辑需要改。

如果新语法使用新的分隔符（例如 `? :`），mutation sweep 默认不会删除它；需要手动构造错误用例，或扩展脚本的 `DELETABLE` 映射（先确认课程对应的错误码）。

---

## 10. 测试与调试

### 10.1 编译和运行

命令行（在工程根目录）：

```bash
javac -encoding UTF-8 -d out -sourcepath . Compiler.java
```

然后准备一个目录放 `testfile.txt`，运行：

```bash
java -cp <out目录的绝对路径> Compiler -v
```

`-v` 会把写出的 `error.txt`/`symbol.txt` 同时打印到控制台。

IDEA：

- 打开工程根目录；
- 运行配置 **Compiler (testfile.txt)**；
- 工作目录设为工程根目录；
- Program arguments 可以写 `-v`。

### 10.2 当前阶段的“测试”是什么

因为还没有代码生成：

- 正确程序：确认没有 `error.txt`，`symbol.txt` 内容符合预期；
- 错误程序：确认 `error.txt` 恰好一行，行号和错误码正确；
- 新语句本身不会出现在输出里——不要期待“运行结果”；
- 用包含声明的样例让 `symbol.txt` 有可见内容；
- 用错误样例/mutation sweep 证明解析器真的走到了新分支。

### 10.3 临时打印 AST / token

**token**（临时加在 `Compiler.main` 里）：

```java
for (Token t : tokens) {
    System.out.println(t.getLineNum() + " " + t.getType() + " " + t.getValue());
}
```

**AST**（临时加一个静态方法，debug 用，提交前删掉）：

```java
private static void dump(ASTNode n, int depth) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < depth; i++) sb.append("  ");
    sb.append(n.nodeType);
    if (n.kind != null) sb.append(" kind=").append(n.kind);
    if (n.name != null) sb.append(" name=").append(n.name);
    if (n.declType != null) sb.append(" type=").append(n.declType);
    System.out.println(sb);
    for (ASTNode c : n.children) dump(c, depth + 1);
}
```

调用 `dump(compUnit, 0)`。注意：这是调试代码，不要留在正式提交里。

也可以用 IDEA 断点：

- `Parser.parseStmt`：看 `pos`、当前 token、`node.children`；
- `SemanticAnalyzer.analyzeStmt` / `analyzeExp`：看类型和符号表；
- `Diagnostics.merged`：看最终保留了哪些错误。

### 10.4 测试用例类型

新增文法至少准备：

1. **正确程序**：覆盖新语法的主要形态；
2. **边界**：可选部分有/无、空块、嵌套；
3. **错误程序**：缺结束符、类型错误、上下文错误（如果官方有对应错误码）；
4. **回归**：旧样例全部仍然通过。

### 10.5 提交前

```bash
python tools/mutation_sweep.py
python tools/make_submission.py
```

- `mutation_sweep.py`：错误恢复回归；
- `make_submission.py`：拍平、编译、跑样例；
- 上传 `submit/` 里的文件，不要上传带 `package` 的工程目录；
- 正式提交保持 `Diagnostics` 顶部开关默认值。

---

## 11. 常见坑

1. **只加了 `TokenType`，忘了 `KeywordTable` / `OperatorTable`**
   - 新词会被当成 `IDENFR` 或拆成别的符号，Parser 永远看不到它。

2. **双字符运算符被拆开**
   - `+=` 要放在 `TWO_CHAR`，否则会先匹配 `+`，再匹配 `=`。
   - 注意 `TWO_CHAR` 在单字符表之前检查。

3. **加了 `StmtKind`，但 `analyzeStmt` 没分支**
   - 语义阶段会走到最后的“其他形式”分支，可能静默通过；符号/错误都不对。
   - 新语句一定要有对应的语义分支，即使只是 `return;`。

4. **`expect` 失败后继续硬解析**
   - 会产生连锁错误；失败后要么返回，要么用 `canStartExp()` 守卫。
   - 新增语法时，先想“缺结束符时当前 token 是什么”。

5. **可选 Exp 没加 `canStartExp()`**
   - 会把 `}`、`;`、`)` 当表达式吃掉，后面的解析全乱。

6. **同一行报了两条不同的语法错误**
   - `addParser` 不按行去重，`merged()` 只去重完全相同的 `(行号, 码)`；
   - 两条不同码会同时输出，违反“每行最多一个错误”。
   - 新增语法的恢复逻辑要保证只报一条。

7. **`int a = a;` 解析到了自己**
   - `analyzeDef` 必须“先检查初值，最后插入符号”。
   - 新增声明形式也要遵守这个顺序。

8. **忘记 `enterScope/exitScope`**
   - 作用域编号、`symbol.txt` 顺序、同名遮蔽都会错。

9. **忘记 `loopDepth` / `switchDepth`**
   - `break`/`continue` 的 m 类错误会误报或漏报。
   - `continue` 只认 while；switch 不算循环。

10. **忘记 `curFuncRet`**
    - `return` 的 f/e 检查会错。

11. **数组/void 当基本类型用**
    - 参与运算、作为条件、作为下标都要报 e。
    - 用 `TypeName.isScalar` / `analyzeExp` 的返回值判断。

12. **新类型只改了 `TypeName`**
    - `Symbol.typeName()`、`valueType()`、`Parser.parseBType/parseFuncType`、IR 类型映射都要同步。

13. **新增声明关键字，但没改“是不是声明”的判断**
    - `parseCompUnit`、`parseBlockItem`、`parseDecl`、`isFuncDef` 都各有一份首 token 判断；
    - 新声明关键字要同时加进去，否则会被当成语句/表达式。

14. **新增语句/运算符后没有测试**
    - 至少加一个正确样例；如果含 `; ) ]`，跑 mutation sweep；
    - 错误程序要验证行号和错误码。

15. **直接上传工程目录**
    - 平台要的是无 `package` 的平铺目录；用 `make_submission.py` 生成 `submit/`。

16. **用了 Java 9+ 语法**
    - 平台是 Java 8；不要用 `var`、`List.of`、switch 表达式、record 等。

17. **改了 `Diagnostics` 的消融开关忘了改回来**
    - 正式提交保持默认值（`REPORT_* = true`、`BLOCK_SEMA_CODES = ""`、`ONLY_FIRST_ERROR = false`、`NO_SEMA_ON_SYNTAX_LINE = true`）。

---

## 12. 接 IR / LLVM / MIPS 时的注意事项

前端与代码生成已经完成；新增文法若要生成代码，按下面的清单检查：

1. **二元运算符要在 AST 里保存**
   - `ASTNode.opTokens` 已实现，`Parser` 的 `parseMulExp/parseAddExp/parseRelExp/parseEqExp`
     以及 `parseLAndExp/parseLOrExp` 会记录；
   - 新增二元运算符时从第一天起记录，避免 `IrBuilder` 丢运算符。

2. **名字解析结果要能从中端拿到**
   - `SemanticAnalyzer` 已在 LVal、函数调用、声明、形参节点上写 `ASTNode.symbol`
     （见 `DESIGN.md` 6.11.2）；
   - 新增需要解析名字的节点时，同样在该处标注。

3. **常量值/数组长度要能求值**
   - `ConstEvaluator` 已实现，`IrBuilder` 在处理声明时把常量值/数组元素填入 `Symbol`；
   - 新增常量场景（例如新的初值形式）时，要在 `ConstEvaluator` 和 `evalArrayInit` 里补分支。

4. **代码生成两端都要补**
   - `IrBuilder` 生成 IR；`LlvmEmitter`/`MipsEmitter` 一般无需为新语句改结构，
     但如果引入新的 IR 指令，两个 emitter 和 `IrVerifier` 都要同步；
   - 新增运行时函数时，同时补 `LlvmEmitter` 的声明与 `MipsEmitter` 的系统调用映射。

5. **新语句的 lowering 位置**
   - `IrBuilder.genStmt` 加分支；
   - 新表达式在 `IrBuilder.genExpr` / `genCond`；
   - 类型映射在 `LlvmEmitter`。

6. **不要在前端写 IR 逻辑**
   - 前端只负责语法/语义和必要的标注；
   - IR 生成在 `sysy/ir`，优化在 `sysy/opt`，目标代码在 `sysy/codegen`。

7. **新语法如果影响运行时库/ABI**
   - 例如新的 I/O 函数、新的参数类型，要同步 `libsysy.ll` 的声明和调用约定；
   - 参考 `DESIGN.md` 第 9 章。

---

## 13. 速查表

### 13.1 文法 → 方法

| 文法 | Parser | 语义入口 |
|---|---|---|
| CompUnit | `parseCompUnit` | `analyze` |
| Decl | `parseDecl` | `analyzeConstDecl` / `analyzeVarDecl` |
| ConstDecl | `parseConstDecl` | `analyzeConstDecl` |
| ConstDef | `parseConstDef` | `analyzeDef` |
| VarDecl | `parseVarDecl` | `analyzeVarDecl` |
| VarDef | `parseVarDef` | `analyzeDef` |
| FuncDef | `parseFuncDef` | `analyzeFuncDef` |
| MainFuncDef | `parseMainFuncDef` | `analyzeMainFuncDef` |
| Block | `parseBlock` | `analyzeBlock` |
| Stmt | `parseStmt` | `analyzeStmt` |
| CaseStmt | `parseCaseStmt` | `analyzeSwitch`（内部） |
| Exp | `parseExp` | `analyzeExp` |
| Cond | `parseCond` | `checkCond` |
| LVal | `parseLVal` | `checkLVal` |
| PrimaryExp | `parsePrimaryExp` | `analyzeExp` |
| UnaryExp | `parseUnaryExp` | `analyzeUnaryExp` |
| MulExp / AddExp / RelExp / EqExp | `parseXxxExp` | `analyzeBinary` |
| LAndExp / LOrExp | `parseXxxExp` | `analyzeBinary` |
| ConstExp | `parseConstExp` | `constExpType` / `analyzeExp` |

### 13.2 文件 → 什么时候改

| 文件 | 什么时候改 |
|---|---|
| `Compiler.java` | 新阶段、新输出模式、命令行参数 |
| `ErrorCode.java` | 新错误类别（确认课程要求） |
| `Diagnostics.java` | 一般不改；只有诊断策略变化时 |
| `TypeName.java` | 新基本类型/新取值类型 |
| `TokenType.java` | 新关键字/运算符/字面量类型 |
| `KeywordTable.java` | 新关键字 |
| `OperatorTable.java` | 新运算符/界符 |
| `Lexer.java` | 新的扫描形态（不是普通关键字/运算符时） |
| `AstType.java` | 新节点/新语句形态/新初值形态 |
| `Parser.java` | 新产生式 |
| `ASTNode.java` | 新字段（如 `opTokens`、`symbol`） |
| `Symbol.java` | 新类型/新符号信息（如 `constValue`、`arrayLength`） |
| `SymbolTable.java` | 一般不改；作用域策略变化时 |
| `SemanticAnalyzer.java` | 新语义规则/新节点检查 |
| `sysy/ir/IrBuilder.java` | 新语句/新表达式的 lowering |
| `sysy/ir/IrInstruction.java` / `IrOp.java` | 新增 IR 指令（需同步两个 emitter 与 `IrVerifier`） |
| `sysy/ir/ConstEvaluator.java` | 新的编译期常量形式（如新初值形态） |
| `sysy/opt/*` | 新增优化 pass（实现 `IrPass` 并在 `Optimizer` 注册） |
| `sysy/codegen/LlvmEmitter.java` / `MipsEmitter.java` | 新 IR 指令、新运行时函数 |
| `tools/samples/*.sy` | 新文法的正确样例 |
| `tools/mutation_sweep.py` | 新分隔符需要扩展扫描时 |

### 13.3 命令

```bash
# 编译
javac -encoding UTF-8 -d out -sourcepath . Compiler.java

# 运行（在放有 testfile.txt 的目录）
java -cp <out绝对路径> Compiler -v

# 开启常量折叠
java -cp <out绝对路径> Compiler -O1

# 错误恢复回归
python tools/mutation_sweep.py

# 代码生成回归（81 例，需 tools/mars/Mars4_5.jar）
python tools/run_codegen_tests.py
python tools/run_codegen_tests.py --opt-diff   # 追加 O0/O1 输出一致校验

# LLVM IR 语义回归（18 例，需 llvmlite）
python tools/run_llvm_jit_tests.py

# 生成提交目录
python tools/make_submission.py
```

### 13.4 推荐练习顺序

1. **`do-while`**（第 6 章）：新关键字 + 新语句，最简单完整。
2. **`+=`**（第 7 章）：新运算符 + 语句级语义。
3. **一个新的二元表达式运算符**（如 `**`）：练习运算符记录、优先级、语义类型。
4. **一个新的声明形式**：练习 `parseDecl/parseBlockItem/parseCompUnit` 的多处首 token 判断。
5. **一个新的错误码/类型**：练习 `ErrorCode`、`TypeName`、`Symbol.typeName`、测试。

每做完一个，都跑一遍 mutation sweep 和 `make_submission.py`，保持提交目录可用。

---

## 附：一句话总结

- **Lexer**：字符变 token；
- **Parser**：token 变 AST，负责错误恢复；
- **SemanticAnalyzer**：AST + 符号表，负责名字/类型/作用域检查；
- **IrBuilder**：带标注的 AST 变内存 IR，`IrVerifier` 兜住结构错误；
- **LlvmEmitter / MipsEmitter**：同一份 IR 出两个目标，不回头解析 LLVM 文本；
- **Compiler**：串起来，决定写 error.txt 还是 symbol/llvm_ir/mips；
- **新增文法**：Token → AstType → Parser → Semantic → `IrBuilder` → 测试；
- **最容易被扣分的地方**：错误恢复连锁、同一行多报、行号错、漏语义分支、漏 `opTokens` 标注。
