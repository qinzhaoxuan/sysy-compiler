# 从语法树到中间代码：`IrBuilder` 实现说明

> **文档范围**
>
> 本文只讲一件事：**语义分析之后的 AST，是怎样一步步变成 `IrModule` 的**。
> 对应代码是 `sysy/ir/IrBuilder.java`（955 行）和 `sysy/ir/ConstEvaluator.java`（253 行）。
> 文中的方法名、行数与 IR 指令清单均已对照仓库源码核对（2026-12-12）。
>
> 阅读本文不需要重新看词法/语法/语义的实现，只需要知道：
> 前端最后留下了一棵**带标注的 AST**；`IrBuilder` 直接消费这棵树。
>
> 整体架构、LLVM/MIPS 后端、优化框架见 `CODEGEN_ARCHITECTURE.md`；
> 本文把"AST → IR"这一段拆开讲透。

---

## 0. 一句话概括

`IrBuilder` 做的是**一次自顶向下的、语义制导的 AST 遍历**：

- 按 `nodeType` / `kind` 分派到 `genGlobalDecl`、`genFuncDef`、`genStmt`、`genExpr` 等方法；
- 遇到声明就分配存储（`alloca` / `IrGlobal`）；
- 遇到表达式就发射计算指令，结果放进新的临时值；
- 遇到控制流就创建基本块，用 `br` / `condbr` 连接；
- 常量表达式交给 `ConstEvaluator` 在编译期算掉。

它**不重新做语义检查**，只接受语义阶段无错误的 AST。

```
带标注 AST
   │
   ▼
IrBuilder.build()
   ├─ genGlobalDecl()      全局变量 / 数组 / static
   ├─ genFuncDef()         函数 + 形参
   │    └─ genBlock()
   │         ├─ genLocalDecl()   局部声明
   │         └─ genStmt()        语句
   │              └─ genExpr()   表达式
   │                   └─ genCond()  短路 / 条件
   │
   └─ ConstEvaluator.eval()  常量表达式
   │
   ▼
IrModule
```

---

## 1. 输入：AST 上到底有什么

### 1.1 `ASTNode` 的字段

`sysy/parser/ASTNode.java` 里，每个节点只有少量字段，代码生成只读其中与它相关的：

| 字段 | 类型 | 用途 |
|---|---|---|
| `nodeType` | `String` | 节点类型，取值见 `AstType`，如 `"AddExp"`、`"Stmt"`、`"VarDef"` |
| `kind` | `String` | 同名节点的"形态"：语句种类、case/default、初值形态 |
| `declType` | `String` | 声明类型/返回类型：`"int"` / `"char"` / `"void"` |
| `name` | `String` | 标识符：声明名、LVal 名、函数调用名 |
| `token` | `Token` | 定位用：行号、字面量原文 |
| `formatStr` | `String` | `printf` 的格式串（含引号） |
| `isConst` / `isStatic` / `isArray` | `boolean` | 声明修饰 |
| `opTokens` | `List<Token>` | 链式表达式的运算符，长度 = `children.size() - 1` |
| `symbol` | `Symbol` | 语义分析解析出的符号 |
| `children` | `List<ASTNode>` | 子节点，按产生式右部顺序 |

代码生成**不建自己的符号表**，也不重新解析名字：`symbol` 已经挂在节点上了。

### 1.2 关键节点的形状

#### 顶层：`CompUnit`

```
CompUnit
├── Decl          全局声明
├── FuncDef       普通函数
└── MainFuncDef   main 函数
```

`IrBuilder.build()` 就按这个顺序遍历。

#### 声明：`Decl → ConstDecl / VarDecl → ConstDef / VarDef`

以变量声明为例：

```
VarDecl
├── [0] BType          'int' / 'char'
└── [1..] VarDef
      ├── ConstExp?    数组长度（仅数组）
      └── InitVal?     初值
```

初值有 3 种形态（`AstType.InitKind`）：

| `kind` | 结构 | 例子 |
|---|---|---|
| `null` | `[Exp]` 单个表达式 | `int a = 1;` |
| `"brace"` | `[Exp...]` 花括号列表 | `int a[3] = {1,2,3};` |
| `"string"` | 无 children，`token` 是字符串 | `char s[] = "abc";` |

#### 表达式：链式结构 + `opTokens`

文法里的二元表达式是链式的，AST 也保持链式：**运算符不建节点，只放在 `opTokens`**。

例如 `a + b - c`：

```
AddExp
├── children = [a, b, c]
└── opTokens = [+, -]
```

这比"每个运算符建一个 BinaryExp 节点"更省节点，但要求代码生成按 `opTokens` 还原左结合：

```
((a + b) - c)
```

`RelExp`、`EqExp`、`LAndExp`、`LOrExp` 也是同样的结构。

> 说明：上面和下文为了可读性，用操作数直接表示 children；
> 实际 AST 里 `AddExp` 的 children 是 `MulExp`，`MulExp` 下面还有 `UnaryExp` / `PrimaryExp`
> 等透明包装节点。`genExpr` 会递归穿透这些包装，最终落到数字、LVal、函数调用等实际节点。

#### 语句：`Stmt` + `kind`

`Stmt` 用一个 `kind` 区分九种形态：

| `kind` | 文法 | `children` |
|---|---|---|
| `"assign"` | `LVal '=' Exp ';'` | `[LVal, Exp]` |
| `"if"` | `if (Cond) Stmt [else Stmt]` | `[Cond, Stmt]` 或 `[Cond, Stmt, Stmt]` |
| `"while"` | `while (Cond) Stmt` | `[Cond, Stmt]` |
| `"switch"` | `switch (Exp) { CaseStmt }` | `[Exp, CaseStmt...]` |
| `"break"` | `break;` | `[]` |
| `"continue"` | `continue;` | `[]` |
| `"return"` | `return [Exp];` | `[]` 或 `[Exp]` |
| `"printf"` | `printf(StringConst, Exp...)` | `[Exp...]`（格式串在 `formatStr`） |
| `null` | `{ ... }` 或 `[Exp];` | `[Block]` 或 `[]` / `[Exp]` |

#### `LVal`：标量还是数组元素

```
LVal
├── 无下标：children = []          -> 变量本身
└── 有下标：children = [Exp]       -> 数组元素
```

`LVal.symbol` 指向该名字的 `Symbol`；如果是数组，`Symbol.isArray = true`，
`LVal` 有没有 children 就表示"整个数组"还是"某个元素"。

#### `UnaryExp`：四种形态

```
UnaryExp
├── 函数调用：name != null，children = [FuncRParams?]
├── 一元运算：children = [UnaryOp, UnaryExp]
├── 显式转换：children = [BType, UnaryExp]
└── 其他：    children = [PrimaryExp]
```

`IrBuilder.genUnary()` 就是按这个顺序判断的。

#### 函数：`FuncDef` / `MainFuncDef`

```
FuncDef
├── [0] FuncType          'void' / 'int' / 'char'
├── [1] FuncFParams?      形参列表
└── 最后 Block            函数体
```

`FuncDef` 的 `declType` 是返回类型，`name` 是函数名；
`MainFuncDef` 没有参数，固定返回 `int`。

### 1.3 `Symbol` 上的标注

语义分析在 `Symbol` 上留下代码生成需要的信息：

| 字段 | 谁填 | 代码生成怎么用 |
|---|---|---|
| `baseType` | 语义 | `int` / `char`，映射到 `i32` / `i8` |
| `isConst` / `isStatic` / `isArray` / `isFunc` | 语义 | 决定存储方式、是否折叠常量、是否函数调用 |
| `scopeId` | 语义 | 生成唯一的局部名：`name.scopeId` |
| `returnType` / `paramTypes` | 语义 | 函数签名 |
| `isGlobal` | 语义 | 全局变量 vs 局部变量 |
| `isParam` | 语义 | 形参槽处理 |
| `arrayLength` | **IrBuilder** | 数组分配大小 |
| `constValue` | **IrBuilder** | 标量常量折叠 |
| `constArray` | **IrBuilder** | 常量数组求值 |

注意最后三个字段：**字段声明在 `Symbol`，但值由中端填写**。语义阶段只负责"这个名字是什么"，
`IrBuilder` 负责"它的存储多大、初值是多少"。

### 1.4 输入契约

`IrBuilder` 的构造参数只有 `ASTNode compUnit`：

```java
IrModule ir = new IrBuilder(compUnit).build();
```

它信任三件事：

1. 前端已经报过所有错误；有错误的程序不会调用 `IrBuilder`；
2. `LVal` / 调用 / 声明 / 形参节点上的 `symbol` 已经挂好；
3. 链式表达式的 `opTokens` 长度等于 `children.size() - 1`。

任何一条不成立，都是编译器内部 bug，而不是源程序错误。

---

## 2. 输出：中间代码的最小模型

`IrBuilder` 产出的是一个 `IrModule` 对象图。这里只列与"AST → IR"直接相关的部分。

### 2.1 容器

```
IrModule
├── List<IrGlobal>    全局变量、全局数组、static 局部
├── List<IrString>    字符串常量池
└── List<IrFunction>
      ├── List<IrParam>
      └── List<IrBasicBlock>
            └── List<IrInstruction>
```

- `IrFunction` 的 `entry` 固定是第一个块；
- 每个基本块必须以终结指令（`br` / `condbr` / `ret` / `unreachable`）结尾；
- 每个函数有独立的临时值编号 `t0, t1, ...` 和标签编号 `L0, L1, ...`。

### 2.2 类型

```java
I32         int
I8          char（值归一化到 0..255）
PTR(T)      指向 T 的地址，如 i32*、i8*
ARRAY(n,T)  长度为 n 的数组对象
VOID        仅函数返回类型
```

### 2.3 值

| 值 | 含义 | 什么时候产生 |
|---|---|---|
| `IrConst` | 字面量 | 数字、字符、编译期常量 |
| `IrTemp` | 指令结果 | 表达式、GEP、调用 |
| `IrParam` | 形参入口值 | 函数形参 |
| `IrLocal` | `alloca` 结果（地址） | 局部变量/数组/形参槽 |
| `IrGlobal` | 全局/静态地址 | 全局变量、static 局部 |
| `IrString` | 字符串地址 | 字符串常量 |

### 2.4 指令

```text
ALLOCA  LOAD  STORE  GEP
BIN     ICMP  ZEXT   TRUNC
CALL    BR    COND_BR RET  UNREACHABLE
```

### 2.5 存储模型

- 局部变量、局部数组、形参一律在 entry 块 `alloca`，用 `load/store` 访问；
- 表达式结果用临时值；
- **不强制 SSA，不生成 phi**；
- 短路 `&&` / `||` 用基本块 + 结果槽；
- 所有 `alloca` 都插到 entry 块开头。

这套模型的选择理由见 `CODEGEN_ARCHITECTURE.md` 第 4.7 节；本文重点讲"怎么生成"。

---

## 3. 构建器的整体结构

### 3.1 入口：`build()`

```java
public IrModule build() {
    for (ASTNode child : compUnit.children) {
        String t = child.nodeType;
        if (AstType.DECL.equals(t)) {
            genGlobalDecl(child);
        } else if (AstType.FUNC_DEF.equals(t)) {
            genFuncDef(child);
        } else if (AstType.MAIN_FUNC_DEF.equals(t)) {
            genMainFuncDef(child);
        }
    }
    return module;
}
```

顶层只有三种节点：全局声明、普通函数、`main`。遍历顺序就是源码顺序，
所以"先声明的全局变量对后面的函数可见"这一点自然成立。

### 3.2 内部状态

| 字段 | 作用 |
|---|---|
| `module` | 正在构建的 `IrModule` |
| `localSlots: Map<Symbol, IrLocal>` | 局部变量/数组/形参槽的地址 |
| `globalSlots: Map<Symbol, IrGlobal>` | 全局变量/数组/static 的地址 |
| `arrayParams: Set<Symbol>` | 标记数组形参，决定"槽里存指针"还是"对象地址" |
| `func` / `cur` | 当前函数 / 当前基本块 |
| `breakTargets` | break 目标块栈 |
| `continueTargets` | continue 目标块栈 |
| `staticCounter` | static 局部变量唯一命名 |

关键点：**Map 的键是 `Symbol` 对象本身，不是名字字符串**。
这样不同作用域的同名变量天然区分，不需要在 IR 层再模拟作用域。

### 3.3 发射辅助

| 方法 | 作用 |
|---|---|
| `emit(inst)` | 往当前块追加指令；当前块已终结则抛异常 |
| `emitAlloca(local)` | 把 alloca 插到 entry 块**开头** |
| `emitStore(value, addr, type)` | 发射 `STORE` |
| `emitLoad(addr, type)` | 新建临时值并发射 `LOAD` |
| `emitBinary(op, l, r, type)` | 新建临时值并发射 `BIN` |
| `emitIcmp(pred, l, r)` | 新建临时值并发射 `ICMP`（结果 i32） |
| `newBlock()` | 在函数内新建 `L0, L1, ...` |
| `startBlock(b)` | 把 `cur` 切到 `b` |

`emitAlloca` 的细节：

```java
private void emitAlloca(IrLocal local) {
    IrInstruction inst = IrInstruction.alloca(local);
    inst.parent = func.entry;
    func.entry.insert(0, inst);     // 插到 entry 开头
}
```

所以一个函数里局部变量的 `alloca` 顺序与声明顺序相反；
这不影响语义，两个后端都不依赖 alloca 顺序。

### 3.4 命名与确定性

| 对象 | 命名 | 例子 |
|---|---|---|
| 临时值 | `%t<编号>` | `%t0`、`%t1` |
| 基本块 | `L<编号>` | `L0`、`L1` |
| 局部变量 | `<名字>.<scopeId>` | `a.4` |
| 形参槽 | `<名字>.<scopeId>.addr` | `n.2.addr` |
| 全局变量 | `@<名字>` | `@g` |
| 字符串 | `@.str<编号>` | `@.str0` |
| static 局部 | `@.static.<函数>.<变量>.<序号>` | `@.static.main.x.0` |

`IrFunction.uniqueName` 还会在冲突时追加 `.1`、`.2`，保证函数内局部名唯一。
所有编号都是确定性的：同样输入必得同样 IR。

---

## 4. 类型映射：SysY → IR

| SysY | IR 表示 | 说明 |
|---|---|---|
| `int` | `I32` | 32 位有符号 |
| `char` | `I8` | 8 位无符号，值归一化到 0..255 |
| `void` | `VOID` | 仅函数返回 |
| 局部数组 | `IrLocal(ARRAY(n, elem))` | alloca 的分配类型是数组对象 |
| 全局数组 | `IrGlobal(ARRAY(n, elem))` | 全局对象 |
| 数组形参 | `IrParam(PTR(elem))` | 形参类型是元素指针 |
| 数组整体使用 | `PTR(elem)` | 数组到指针的 decay |

### 4.1 `int` / `char` 的运算规则

代码生成必须和语义阶段保持一致：

- `int`：32 位有符号；除法/取余 `sdiv/srem`；比较 `slt/sle/sgt/sge`；
- `char`：8 位无符号；算术结果模 256；除法/取余 `udiv/urem`；
  比较 `ult/ule/ugt/uge`；
- 关系/相等表达式的结果统一是 `i32` 0/1。

`IrBuilder` 的 `arithOpName()` 和 `comparePredicate()` 根据操作数类型选择这些名字。

### 4.2 数组与指针

- `ARRAY(n, T)` 表示"数组对象"本身，出现在 `alloca` / 全局变量的分配类型上；
- `PTR(T)` 表示"元素的地址"，出现在 GEP 结果、数组形参、字符串首元素指针上；
- 数组作为值使用（传参、`printf("%s")`）时，先 `GEP` 下标 0 退化成 `PTR(T)`。

---

## 5. 全局声明

### 5.1 遍历结构

```java
private void genGlobalDecl(ASTNode decl) {
    for (ASTNode d : decl.children) {
        if (AstType.CONST_DECL.equals(d.nodeType)) {
            for (int i = 1; i < d.children.size(); i++) {
                if (AstType.CONST_DEF.equals(d.children.get(i).nodeType))
                    genGlobalDef(d.children.get(i));
            }
        } else if (AstType.VAR_DECL.equals(d.nodeType)) {
            // 同样处理 VarDef
        }
    }
}
```

`Decl` 本身只是在外面包一层；真正的内容在 `ConstDecl` / `VarDecl` 里：
它们的 `[0]` 是 `BType`，`[1..]` 是具体的 `ConstDef` / `VarDef`。
每个 `Def` 节点上有 `symbol`，`genGlobalDef` 直接用它。

### 5.2 标量

```java
if (s.isConst) {
    s.constValue = val;           // 标量常量：不分配存储
    return;
}
IrGlobal g = new IrGlobal(s.name, elem, s.isStatic, false, new int[]{val});
module.addGlobal(g);
globalSlots.put(s, g);
```

- **全局常量标量**：不分配存储，使用处直接变成 `IrConst`；
- **全局变量标量**：分配 `IrGlobal`，初值在编译期算好。

### 5.3 数组与初值

```java
int len = arrayLengthOf(def);                 // ConstEvaluator.evalInt
int[] vals = evalArrayInit(def, s, len);      // 字符串/花括号/补 0
s.arrayLength = len;
if (s.isConst) s.constArray = vals;
IrGlobal g = new IrGlobal(s.name, IrType.arrayOf(len, elem), s.isStatic, s.isConst, vals);
```

`evalArrayInit` 支持三种初值：

1. 没有初值：全部 0；
2. `kind = "string"`：解码字符串字节，写入 char 数组，缺省补 0；
3. `kind = "brace"`：逐个用 `ConstEvaluator.eval` 求值，缺省补 0。

全局数组的初值直接进 `IrGlobal.init`，不需要在 IR 里逐元素 store。

### 5.4 `static` 局部变量

`static` 局部在 `genLocalDef` 里处理，但存储提升为模块级 `IrGlobal`：

```java
IrGlobal g = new IrGlobal(staticName(s), ..., true, s.isConst, vals);
module.addGlobal(g);
globalSlots.put(s, g);
```

名字用 `.static.<函数>.<变量>.<序号>`，`internal = true`；
这样它跨函数调用保持状态，但不会和用户全局名冲突。

### 5.5 字符串

字符串不单独建 IR 指令，而是登记到模块的字符串池：

```java
IrString s = module.internString(bytes);   // 自动补结尾 0，按内容去重
IrValue ptr = stringPointer(s);            // GEP 下标 0，得到 i8*
```

`IrModule.internString` 用字节内容作为 key，所以相同字符串只存一份。

---

## 6. 函数与形参

### 6.1 `genFuncDef`

```java
IrType retType = isVoid(node.declType) ? IrType.VOID : irType(node.declType);
func = new IrFunction(node.name, retType);
module.addFunction(func);
cur = func.entry;
localSlots.clear();
arrayParams.clear();
breakTargets.clear();
continueTargets.clear();
```

然后处理形参、生成函数体、补终结指令。

### 6.2 形参：`IrParam` + 一个槽

```java
IrType vt = ps.isArray ? IrType.pointerTo(irType(ps.baseType))
                       : irType(ps.baseType);
IrParam param = func.addParam(ps.name + "." + ps.scopeId, vt);
IrLocal slot = new IrLocal(
        func.uniqueName(ps.name + "." + ps.scopeId + ".addr"), vt);
emitAlloca(slot);
localSlots.put(ps, slot);
if (ps.isArray) arrayParams.add(ps);
emitStore(param, slot, vt);
```

以 `int sum(int n)` 为例，生成的 IR 是：

```llvm
define i32 @sum(i32 %n.2) {
entry:
  %n.2.addr = alloca i32
  store i32 %n.2, i32* %n.2.addr
  ...
}
```

- `%n.2` 是 `IrParam`；
- `%n.2.addr` 是形参槽；
- 进入函数先 `store`，之后 `n` 就按普通局部变量处理。

数组形参 `int a[]` 的 `vt` 是 `PTR(i32)`，槽的类型是 `PTR(PTR(i32))`
（槽里存的是元素指针）；取用时先 `load` 槽，得到 `i32*`。

### 6.3 `main`

```java
func = new IrFunction("main", IrType.I32);
```

`main` 没有形参，返回 `i32`。

### 6.4 `finishFunction`

```java
if (!cur.terminated()) {
    if (func.retType == IrType.VOID) {
        cur.add(IrInstruction.ret(null, IrType.VOID));
    } else {
        cur.add(IrInstruction.ret(IrConst.zero(func.retType), func.retType));
    }
}
```

即使源码依赖文法保证的末尾 `return`，IR 也保证每个基本块有终结指令。

---

## 7. 局部声明

### 7.1 `genLocalDef` 的分支

`genLocalDecl` 和全局一样，遍历 `ConstDecl/VarDecl` 下的 `Def`，真正处理在 `genLocalDef`：

```java
if (s.isStatic) {              // static：提升为模块级全局
    ...
    return;
}
if (s.isConst && !s.isArray) { // 常量标量：不分配存储
    s.constValue = evalScalarInit(def, s);
    return;
}
if (s.isArray) {               // 局部数组：alloca + 逐元素初始化
    ...
} else {                       // 局部标量：alloca + 可选初值
    ...
}
```

### 7.2 局部数组

```java
int len = arrayLengthOf(def);
s.arrayLength = len;
IrLocal slot = new IrLocal(func.uniqueName(localBaseName(s)),
                           IrType.arrayOf(len, elem));
emitAlloca(slot);
localSlots.put(s, slot);
if (s.isConst) s.constArray = evalArrayInit(def, s, len);
ASTNode init = findInit(def);
if (init != null) genArrayInit(slot, init, elem, len);
```

`genArrayInit`：

- 字符串初值：逐字节 `GEP + STORE`，写 `i8`；
- 花括号初值：逐元素 `genExpr`（或补 0），`GEP + STORE`；
- 没有初值：不生成初始化指令，alloca 的内容在语义上由用户保证先写后读。

### 7.3 数组元素地址

```java
private IrValue arrayElementAddr(IrValue arrayBase, IrValue index, IrType elem) {
    IrTemp t = func.newTemp(IrType.pointerTo(elem));
    emit(IrInstruction.gep(t, arrayBase, index));
    return t;
}
```

GEP 在 IR 里统一表示为：

```
%t = gep base, index
```

具体是"数组对象 + 0 + index"还是"元素指针 + index"，由 `base` 的类型决定，
在后端 emitter 里展开。

### 7.4 局部常量标量

不分配 alloca，直接把值存在 `Symbol.constValue`；
`genLVal` 读到常量时返回 `IrConst`，连 `load` 都不生成。

---

## 8. 语句 lowering

### 8.1 `genBlock`

```java
private void genBlock(ASTNode block) {
    for (ASTNode item : block.children) {
        if (cur.terminated()) break;          // 不可达语句不再生成
        if (!AstType.BLOCK_ITEM.equals(item.nodeType) || item.children.isEmpty())
            continue;
        ASTNode only = item.children.get(0);
        if (AstType.DECL.equals(only.nodeType)) {
            genLocalDecl(only);
        } else if (AstType.STMT.equals(only.nodeType)) {
            genStmt(only);
        }
    }
}
```

`BlockItem` 只是包装层，真正的节点是 `Decl` 或 `Stmt`。
一旦当前块被 `return` / `break` / `br` 终结，后面的语句不再生成。

### 8.2 赋值

```java
if (AstType.StmtKind.ASSIGN.equals(kind)) {
    ASTNode lval = ..., exp = ...;          // 从 children 里找
    IrValue addr = genAddr(lval);           // 先算地址
    IrValue v = (exp != null) ? genExpr(exp) : IrConst.i32(0);
    emitStore(v, addr, v.type);
    return;
}
```

顺序是：**先算左值地址，再算右值，最后 store**。
数组整体赋值在语义阶段已被拒绝，`genAddr` 对数组整体返回 `null`，这里不会遇到。

### 8.3 `if`

```java
IrBasicBlock thenB = newBlock();
if (elseStmt != null) {
    IrBasicBlock elseB = newBlock();
    IrBasicBlock endB = newBlock();

    genCond(cond, thenB, elseB);            // 条件分流
    startBlock(thenB);
    genStmt(thenStmt);
    if (!cur.terminated()) emit(br(endB));

    startBlock(elseB);
    genStmt(elseStmt);
    if (!cur.terminated()) emit(br(endB));

    startBlock(endB);
} else {
    IrBasicBlock endB = newBlock();
    genCond(cond, thenB, endB);
    startBlock(thenB);
    genStmt(thenStmt);
    if (!cur.terminated()) emit(br(endB));
    startBlock(endB);
}
```

对应 CFG：

```
        cond
       /    \
   thenB    elseB / endB
       \    /
        endB
```

`genCond` 不把条件物化成 0/1，而是直接生成到 `thenB` / `elseB` 的分支；
短路逻辑在 `genCond` 内部完成（见第 10 节）。

### 8.4 `while`

```java
IrBasicBlock condB = newBlock();
IrBasicBlock bodyB = newBlock();
IrBasicBlock endB  = newBlock();

emit(br(condB));                 // 先跳到条件块
startBlock(condB);
genCond(cond, bodyB, endB);      // 条件为真 -> bodyB，否则 -> endB

startBlock(bodyB);
breakTargets.push(endB);
continueTargets.push(condB);
genStmt(body);
continueTargets.pop();
breakTargets.pop();
if (!cur.terminated()) emit(br(condB));   // 回边
startBlock(endB);
```

CFG：

```
entry -> condB <----+
          |         |
      true|         | back edge
          v         |
        bodyB ------+
          |
      false
          v
        endB
```

`continue` 跳到 `condB`，`break` 跳到 `endB`。

### 8.5 `switch`

`genSwitch` 分三步：

1. **求选择表达式**，建 `endB`、每个 case 的块、`defaultB`；
2. **生成分发链**：按源码顺序比较每个 `case` 常量：

   ```java
   IrValue cmp = emitIcmp("eq", sel, caseConstant);
   emitCondBr(cmp, caseBlocks.get(i), nextB);
   startBlock(nextB);
   ```

3. **生成 case 体**：每个 case 结束时，如果没被 `break` / `return` 终结，
   就 `br` 到下一个 case 块（**保留 C 风格贯穿**）；最后一个 case `br endB`。

`break` 在 switch 里的目标也是 `endB`，通过 `breakTargets` 栈实现。

### 8.6 `break` / `continue`

```java
if (AstType.StmtKind.BREAK.equals(kind)) {
    if (!breakTargets.isEmpty()) emit(br(breakTargets.peek()));
    return;
}
if (AstType.StmtKind.CONTINUE.equals(kind)) {
    if (!continueTargets.isEmpty()) emit(br(continueTargets.peek()));
    return;
}
```

用栈而不是单个字段，所以循环里套 `switch`、`switch` 里套循环都能找到正确目标。

### 8.7 `return`

```java
IrValue v = (exp != null) ? genExpr(exp) : null;
if (v == null && func.retType != IrType.VOID) v = IrConst.zero(func.retType);
emit(IrInstruction.ret(v, func.retType));
```

- `void` 函数：`ret void`；
- 非 `void` 函数：`ret T v`；如果没有表达式，补 0（语义阶段已保证合法程序不会走到这里）。

### 8.8 表达式语句和块

`Stmt.kind == null` 的两种情况：

- `Block`：递归 `genBlock`；
- `[Exp] ';'`：递归 `genExpr`，丢弃结果（表达式中的副作用已经发射成指令）。

---

## 9. 表达式 lowering

### 9.1 `genExpr` 的分派

```java
switch (n.nodeType) {
    case AstType.EXP:
    case AstType.CONST_EXP:
    case AstType.COND:
    case AstType.PRIMARY_EXP:
        return genExpr(n.children.get(0));       // 透明节点
    case AstType.NUMBER:   return genNumber(n);
    case AstType.L_VAL:    return genLVal(n);
    case AstType.UNARY_EXP:return genUnary(n);
    case AstType.MUL_EXP:
    case AstType.ADD_EXP:  return genArithChain(n);
    case AstType.REL_EXP:
    case AstType.EQ_EXP:   return genCompareChain(n);
    case AstType.L_AND_EXP:
    case AstType.L_OR_EXP: return genLogicalValue(n);
    default:               return IrConst.i32(0);
}
```

`EXP`、`CONST_EXP`、`COND`、`PRIMARY_EXP` 都只是"包一层"，直接递归第一个孩子。

### 9.2 数字和字符

```java
if (TokenType.CHARCON.equals(n.token.getType())) {
    return IrConst.i8(ConstEvaluator.charValue(n.token.getValue()));
}
return IrConst.i32(ConstEvaluator.intValue(n.token.getValue()));
```

字符常量被解码成 0..255；整型常量按 32 位解析。

### 9.3 `LVal` 与地址模型

这是表达式 lowering 的核心。先区分三类目标：

| 情况 | 生成 |
|---|---|
| 标量常量 | 直接 `IrConst(s.constValue, elem)` |
| 标量变量 | `storageAddr(s)` 得到地址，再 `load` |
| 数组整体 | `arrayBase(s)` 得到首元素指针（decay） |
| 数组元素 | `elementAddr(lval, s)` 得到元素地址，再 `load` |

```java
private IrValue genLVal(ASTNode n) {
    Symbol s = n.symbol;
    if (s == null || s.isFunc) return IrConst.i32(0);

    boolean subscript = !n.children.isEmpty();
    IrType elem = elemType(s);

    if (s.isArray) {
        if (!subscript) return arrayBase(s);
        IrValue addr = elementAddr(n, s);
        return emitLoad(addr, elem);
    }
    if (s.isConst) {
        if (s.constValue == null) return IrConst.zero(elem);
        return new IrConst(s.constValue, elem);
    }
    IrValue addr = storageAddr(s);
    if (addr == null) return IrConst.zero(elem);
    return emitLoad(addr, elem);
}
```

#### `storageAddr`

```java
private IrValue storageAddr(Symbol s) {
    IrLocal local = localSlots.get(s);
    if (local != null) return local;
    return globalSlots.get(s);
}
```

局部变量/数组返回 `IrLocal`，全局变量/数组/static 返回 `IrGlobal`。

#### `arrayBase`：数组 decay

```java
private IrValue arrayBase(Symbol s) {
    IrType elem = elemType(s);
    IrLocal slot = localSlots.get(s);
    if (arrayParams.contains(s) && slot != null) {
        return emitLoad(slot, IrType.pointerTo(elem));
    }
    IrValue obj = storageAddr(s);
    if (obj == null) return IrConst.i32(0);
    if (obj.type.pointee() != null && obj.type.pointee().isArray()) {
        return arrayElementAddr(obj, IrConst.i32(0), elem);
    }
    return obj;
}
```

- **数组形参**：槽里存的就是元素指针，`load` 出来即可；
- **普通数组对象**：`alloca` / 全局的类型是 `PTR(ARRAY(n,T))`，
  先 `GEP 0` 退化成 `PTR(T)`。

#### `elementAddr`：数组下标

```java
IrValue index = genExpr(lval.children.get(0));
if (!index.type.isInteger()) index = IrConst.i32(0);
if (index.type == IrType.I8) {
    IrTemp ext = func.newTemp(IrType.I32);
    emit(IrInstruction.cast(IrOp.ZEXT, ext, index));
    index = ext;
}
IrValue base = arrayParams.contains(s)
        ? emitLoad(localSlots.get(s), IrType.pointerTo(elem))
        : storageAddr(s);
return arrayElementAddr(base, index, elem);
```

两个细节：

1. 下标必须是 `i32`；如果表达式是 `char`，先 `zext`；
2. 数组形参要先从槽里 `load` 出元素指针，普通数组直接用对象地址。

### 9.4 一元运算和显式转换

`genUnary` 按 `UnaryExp` 的形态分派：

```java
if (n.name != null) return genCall(n);          // 函数调用
if (AstType.UNARY_OP.equals(first.nodeType)) {
    IrValue operand = genExpr(n.children.get(1));
    if (NOT)  return emitIcmp("eq", operand, IrConst.zero(operand.type));
    if (MINU) return emitBinary("sub", IrConst.zero(operand.type), operand, operand.type);
    return operand;                              // 一元 +
}
if (AstType.B_TYPE.equals(first.nodeType)) {     // 显式转换
    IrType target = irType(first.declType);
    if (target == I32 && operand.type == I8) emit(ZEXT);
    if (target == I8  && operand.type == I32) emit(TRUNC);
    return operand;
}
return genExpr(first);                           // PrimaryExp
```

- `!x`：`icmp eq x, 0`，结果 i32；
- `-x`：`sub 0, x`，保持操作数类型；
- `+x`：直接返回操作数；
- `(int)c`：`zext`；`(char)i`：`trunc`。

### 9.5 算术链：按 `opTokens` 左结合

AST 里 `a + b - c` 是 `children=[a,b,c]`、`opTokens=[+,-]`。生成器：

```java
IrValue acc = genExpr(n.children.get(0));
for (int i = 1; i < n.children.size(); i++) {
    IrValue rhs = genExpr(n.children.get(i));
    Token op = n.opTokens.get(i - 1);
    String opName = arithOpName(op, acc.type);
    acc = emitBinary(opName, acc, rhs, acc.type);
}
```

`arithOpName` 的映射：

| 运算符 | int | char |
|---|---|---|
| `+` | `add` | `add` |
| `-` | `sub` | `sub` |
| `*` | `mul` | `mul` |
| `/` | `sdiv` | `udiv` |
| `%` | `srem` | `urem` |

char 的加减乘在 LLVM/MIPS 上会按 8 位回绕；MIPS 端还会额外 `andi 0xff`。

### 9.6 比较链

`RelExp` / `EqExp` 也是链式，但比较结果统一变成 `i32` 0/1：

```java
IrValue acc = genExpr(n.children.get(0));
for (...) {
    IrValue rhs = genExpr(n.children.get(i));
    // 混合 char/int 时先 zext，保证两侧类型一致
    if (acc.type == I32 && rhs.type == I8) rhs = toI32(rhs);
    if (acc.type == I8  && rhs.type == I32) acc = toI32(acc);

    String pred = comparePredicate(op, acc.type);
    acc = emitIcmp(pred, acc, rhs);
}
```

`comparePredicate`：

| 运算符 | int | char |
|---|---|---|
| `==` / `!=` | `eq` / `ne` | `eq` / `ne` |
| `<` | `slt` | `ult` |
| `>` | `sgt` | `ugt` |
| `<=` | `sle` | `ule` |
| `>=` | `sge` | `uge` |

比较结果在 IR 里是 i32；LLVM emitter 会补一条 `zext i1 → i32`。

### 9.7 函数调用

```java
private IrValue genCall(ASTNode n) {
    List<IrValue> args = new ArrayList<>();
    for (ASTNode c : n.children) {
        if (!AstType.FUNC_R_PARAMS.equals(c.nodeType)) continue;
        for (ASTNode a : c.children) args.add(genExpr(a));
    }
    Symbol s = n.symbol;
    if (s != null && s.isFunc) {
        IrFunction callee = module.function(s.name);
        ...
        emit(IrInstruction.call(result, callee, null, args, rt));
    } else {
        String name = n.name;
        IrType rt = runtimeReturnType(name);
        emit(IrInstruction.call(result, null, name, args, rt));
    }
}
```

- 用户函数：`callee` 指向 `IrFunction`，调用签名取 `callee.retType`；
- 运行时库（`get_int` / `put_int` / ...）：`runtime` 字段存函数名；
- 实参按源码顺序逐个 `genExpr`，所以求值顺序从左到右。

`runtimeReturnType` 固定了 6 个库函数的返回类型：

| 函数 | 返回 |
|---|---|
| `get_int` | `I32` |
| `get_char` | `I8` |
| `get_string` / `put_*` | `VOID` |

### 9.8 `&&` / `||` 作为值

当 `&&` / `||` 出现在值上下文（赋值、实参、初值）时，走 `genLogicalValue`：

```java
IrLocal res = new IrLocal(func.uniqueName(func.name + ".bool"), IrType.I32);
emitAlloca(res);

IrBasicBlock trueB = newBlock();
IrBasicBlock falseB = newBlock();
IrBasicBlock endB = newBlock();

// 用 genCond 把每个操作数分流到 trueB / falseB
...
startBlock(falseB);
emitStore(IrConst.i32(0), res, IrType.I32);
emit(br(endB));

startBlock(trueB);
emitStore(IrConst.i32(1), res, IrType.I32);
emit(br(endB));

startBlock(endB);
return emitLoad(res, IrType.I32);
```

结果槽里写 0/1，再 `load` 出来。这样不需要 phi。

---

## 10. 条件与短路

### 10.1 `genCond` 的接口

```java
private void genCond(ASTNode node, IrBasicBlock trueB, IrBasicBlock falseB)
```

它**不返回值**，而是保证：条件为真时控制流到 `trueB`，为假时到 `falseB`。
这是短路和 `if/while` 能自然衔接的关键。

### 10.2 递归规则

```java
if (nodeType == COND || EXP) {
    genCond(node.children.get(0), trueB, falseB);
}
else if (nodeType == L_OR_EXP) {
    // a || b || c:
    // 每个中间操作数为假 -> 下一个判断块；为真 -> trueB
    for (int i = 0; i < n - 1; i++) {
        IrBasicBlock mid = newBlock();
        genCond(child[i], trueB, mid);
        startBlock(mid);
    }
    genCond(child[n - 1], trueB, falseB);
}
else if (nodeType == L_AND_EXP) {
    // a && b && c:
    // 每个中间操作数为真 -> 下一个判断块；为假 -> falseB
    for (int i = 0; i < n - 1; i++) {
        IrBasicBlock mid = newBlock();
        genCond(child[i], mid, falseB);
        startBlock(mid);
    }
    genCond(child[n - 1], trueB, falseB);
}
else if (UnaryExp 且运算符是 !) {
    genCond(operand, falseB, trueB);        // 交换真假目标
}
else {
    IrValue v = genExpr(node);
    emitCondBr(v, trueB, falseB);
}
```

### 10.3 一个例子

`if (x > 10 && a[0] < 2) { ... }` 的块布局：

```
entry:
  ... x > 10 ...
  condbr -> L2(判断 a[0]<2) / L1(结束)

L0:  then 体（printf）
      br -> L1

L1:  结束 / return

L2:  a[0] < 2
      condbr -> L0(真) / L1(假)
```

注意：**块的创建顺序是 `L0(thenB)`、`L1(endB)`、`L2(mid)`**，
但执行顺序是 `entry -> L2 -> L0 或 L1`。
块在文件里的排列顺序不等于执行顺序，CFG 由 `br` / `condbr` 决定。

### 10.4 为什么不用 phi

如果 IR 走 SSA，`&&` / `||` 的值形式需要在汇合块放 `phi`。
当前的内存模型用一个 i32 结果槽：

- 真分支 `store 1`，假分支 `store 0`；
- 汇合块 `load`。

代价是多两次访存，收益是 builder 和两个后端都不需要处理 `phi`。
后续如果做 mem2reg，可以把结果槽提升为 SSA，那时再引入 phi 也不迟。

---

## 11. `printf` 的展开

`printf` 不调用 C 的 `printf`，也不在 LLVM 里调用 `printf`，而是展开成运行时库调用：

```java
private void genPrintf(ASTNode stmt) {
    List<IrValue> args = new ArrayList<>();
    for (ASTNode c : stmt.children) {
        if (AstType.EXP.equals(c.nodeType)) args.add(genExpr(c));
    }
    byte[] fmt = ConstEvaluator.decodeString(stmt.formatStr);
    ByteArrayOutputStream seg = new ByteArrayOutputStream();
    int argIndex = 0;
    for (int i = 0; i < fmt.length; i++) {
        int c = fmt[i] & 0xff;
        if (c == '%' && i + 1 < fmt.length) {
            int sp = fmt[i + 1] & 0xff;
            if (sp == 'd' || sp == 'c' || sp == 's') {
                i++;
                flushText(seg);              // 先把前面的文本输出
                IrValue v = args.get(argIndex++);
                if (sp == 'd') emitRuntimeCall("put_int", v, VOID);
                if (sp == 'c') emitRuntimeCall("put_char", v, VOID);
                if (sp == 's') emitRuntimeCall("put_string", v, VOID);
                continue;
            }
        }
        seg.write(c);
    }
    flushText(seg);
}
```

步骤：

1. **先求值全部实参**（保持源码顺序和副作用）；
2. 解码格式串，扫描 `%d` / `%c` / `%s`；
3. 文本片段累积到 `seg`，`flushText` 把它登记为 `IrString`，
   用 `put_string` 输出；
4. 格式符对应 `put_int` / `put_char` / `put_string`；
5. 非 `%d/%c/%s` 的 `%` 当普通字符处理。

`flushText`：

```java
IrString s = module.internString(seg.toByteArray());
IrValue ptr = stringPointer(s);         // GEP 0，得到 i8*
emitRuntimeCall("put_string", ptr, IrType.VOID);
```

例如 `printf("%d\n", x)` 生成：

```llvm
call void @put_int(i32 %x)
%t = getelementptr inbounds [2 x i8], [2 x i8]* @.str0, i32 0, i32 0
call void @put_string(i8* %t)
```

---

## 12. `ConstEvaluator`：编译期常量求值

`ConstEvaluator` 只处理**语义阶段已确认为编译期常量**的表达式：

```java
public static ConstVal eval(ASTNode n)      // 不是常量返回 null
public static Integer evalInt(ASTNode n)    // 必须是 int 常量
```

支持：

- 数字、字符常量；
- 常量标识符、常量数组元素；
- 显式类型转换 `(int)` / `(char)`；
- 一元 `+ - !`；
- 二元算术、关系、相等、逻辑。

规则与运行时一致：

- `char` 按 8 位无符号：算术模 256，除法/取余按无符号，比较按无符号；
- `int` 按 32 位有符号：`/ %` 与 C99 一样向零截断；
- 除以 0 返回 `null`（不报错，语义阶段已保证常量表达式合法）；
- 字符串用 `decodeString` 解码为字节。

`ConstEvaluator` 和 `ConstantFoldingPass` 的区别：

| | `ConstEvaluator` | `ConstantFoldingPass` |
|---|---|---|
| 阶段 | AST → IR 构建时 | IR 优化 |
| 输入 | AST 常量表达式 | IR 中操作数全为常量的指令 |
| 用途 | 数组长度、全局初值、常量数组、case 值 | 删除运行期无用计算 |
| 位置 | `sysy/ir/ConstEvaluator.java` | `sysy/opt/ConstantFoldingPass.java` |

---

## 13. 错误处理与防御

`IrBuilder` **不产生诊断**：

- 前端已经保证程序无错误；有错误的程序不会进入代码生成；
- `Diagnostics` 只被词法/语法/语义使用；
- 遇到缺失标注（`symbol == null`）时做防御性兜底：返回 0 或跳过，而不是报源程序错误；
- `emit()` 往已终结的基本块发射指令时抛 `IllegalStateException`，这是编译器 bug 的信号；
- `IrVerifier` 在优化后检查类型/控制流不变量；失败则驱动不写目标文件。

另外，`genBlock` 在 `cur.terminated()` 后停止生成，所以 `return` 之后的不可达语句
不会污染 IR。

---

## 14. 完整走查：从源码到 IR

用一个覆盖主要特性的程序：

```c
int g = 3;

int sum(int n) {
    int s = 0;
    int i = 1;
    while (i <= n) {
        s = s + i;
        i = i + 1;
    }
    return s;
}

int main() {
    int a[3] = {1, 2, 3};
    int x = sum(2) + g + a[1];
    if (x > 10 && a[0] < 2) {
        printf("%d\n", x);
    }
    return x;
}
```

### 14.1 关键 AST 形状

> 同 1.2 节的说明：下面省略了 `MulExp` / `PrimaryExp` 等透明包装节点，
> 只画到 `genExpr` 真正关心的节点。

`while` 语句：

```
Stmt(kind="while")
├── Cond
│    └── LOrExp -> LAndExp -> EqExp -> RelExp
│          children = [AddExp(i), AddExp(n)]
│          opTokens = [<=]
└── Stmt(kind=null)            // 循环体 Block
```

赋值 `x = sum(2) + g + a[1];`：

```
Stmt(kind="assign")
├── LVal(name="x")
└── Exp
     └── AddExp
          children = [UnaryExp(name="sum"), LVal(name="g"), LVal(name="a")]
          opTokens = [+, +]
```

`if` 条件 `x > 10 && a[0] < 2`：

```
Cond
└── LOrExp
     └── LAndExp
          children = [EqExp(x > 10), EqExp(a[0] < 2)]
          opTokens = [&&]
```

### 14.2 `sum` 函数生成的 IR

（下面是 `llvm_ir.txt` 中 `sum` 的原文；它同时就是 `IrModule` 的文本视图。）

```llvm
define i32 @sum(i32 %n.2) {
entry:
  %i.2 = alloca i32
  %s.2 = alloca i32
  %n.2.addr = alloca i32
  store i32 %n.2, i32* %n.2.addr
  store i32 0, i32* %s.2
  store i32 1, i32* %i.2
  br label %L0
L0:
  %t0 = load i32, i32* %i.2
  %t1 = load i32, i32* %n.2.addr
  %t2.i1 = icmp sle i32 %t0, %t1
  %t2 = zext i1 %t2.i1 to i32
  %cc0 = icmp ne i32 %t2, 0
  br i1 %cc0, label %L1, label %L2
L1:
  %t3 = load i32, i32* %s.2
  %t4 = load i32, i32* %i.2
  %t5 = add i32 %t3, %t4
  store i32 %t5, i32* %s.2
  %t6 = load i32, i32* %i.2
  %t7 = add i32 %t6, 1
  store i32 %t7, i32* %i.2
  br label %L0
L2:
  %t8 = load i32, i32* %s.2
  ret i32 %t8
}
```

逐行对应：

| IR | 来源 |
|---|---|
| `%n.2`、`%n.2.addr` | 形参 `n` 及其 alloca 槽；entry 先 store |
| `%s.2`、`%i.2` | 局部变量 `s`、`i` 的 alloca |
| `store i32 0/1` | `int s = 0; int i = 1;` 的初值 |
| `br label %L0` | `while` 开始前跳到条件块 |
| `L0` 三条 load/icmp/zext | `i <= n` 的比较，结果 i32 0/1 |
| `%cc0` + `br` | `COND_BR`：条件非 0 去 `L1`，否则去 `L2` |
| `L1` | 循环体：`s = s + i; i = i + 1;` |
| `br label %L0` | 循环回边 |
| `L2` | 循环结束，`return s` |

注意 `i <= n` 是 `int`，所以用 `sle`；如果是 `char`，会用 `ule`。

### 14.3 `main` 函数生成的 IR

```llvm
define i32 @main() {
entry:
  %x.4 = alloca i32
  %a.4 = alloca [3 x i32]
  %t0 = getelementptr inbounds [3 x i32], [3 x i32]* %a.4, i32 0, i32 0
  store i32 1, i32* %t0
  %t1 = getelementptr inbounds [3 x i32], [3 x i32]* %a.4, i32 0, i32 1
  store i32 2, i32* %t1
  %t2 = getelementptr inbounds [3 x i32], [3 x i32]* %a.4, i32 0, i32 2
  store i32 3, i32* %t2
  %t3 = call i32 @sum(i32 2)
  %t4 = load i32, i32* @g
  %t5 = add i32 %t3, %t4
  %t6 = getelementptr inbounds [3 x i32], [3 x i32]* %a.4, i32 0, i32 1
  %t7 = load i32, i32* %t6
  %t8 = add i32 %t5, %t7
  store i32 %t8, i32* %x.4
  %t9 = load i32, i32* %x.4
  %t10.i1 = icmp sgt i32 %t9, 10
  %t10 = zext i1 %t10.i1 to i32
  %cc0 = icmp ne i32 %t10, 0
  br i1 %cc0, label %L2, label %L1
L0:
  %t14 = load i32, i32* %x.4
  call void @put_int(i32 %t14)
  %t15 = getelementptr inbounds [2 x i8], [2 x i8]* @.str0, i32 0, i32 0
  call void @put_string(i8* %t15)
  br label %L1
L1:
  %t16 = load i32, i32* %x.4
  ret i32 %t16
L2:
  %t11 = getelementptr inbounds [3 x i32], [3 x i32]* %a.4, i32 0, i32 0
  %t12 = load i32, i32* %t11
  %t13.i1 = icmp slt i32 %t12, 2
  %t13 = zext i1 %t13.i1 to i32
  %cc1 = icmp ne i32 %t13, 0
  br i1 %cc1, label %L0, label %L1
}
```

逐段对应：

| IR | 来源 |
|---|---|
| `%x.4`、`%a.4` | 局部变量 `x`、数组 `a` 的 alloca |
| 三组 GEP + store | `int a[3] = {1,2,3};` 的逐元素初始化 |
| `call i32 @sum(i32 2)` | 用户函数调用，实参是常量 |
| `load i32, i32* @g` | 全局变量读取 |
| `%t6` GEP + `%t7` load | `a[1]`：先算元素地址，再 load |
| `%t8` + store | `x = sum(2) + g + a[1]` |
| `%t9` + `icmp sgt` + zext | `x > 10`，结果 i32 |
| `%cc0` + br L2/L1 | `&&` 的第一段：真去 L2 判断 `a[0] < 2`，假去 L1 |
| `L2` | `a[0] < 2`，再分流到 L0（真）/ L1（假） |
| `L0` | `printf("%d\n", x)`：put_int + put_string |
| `L1` | `return x` |

这里能看得很清楚：

- **数组初始化**是逐元素 `GEP + STORE`，不是整块拷贝；
- **数组元素读取**是 `GEP + LOAD`；
- **`&&` 短路**是基本块链，不是一条布尔运算；
- **`printf`** 被拆成 `put_int` 和 `put_string`；
- **块编号顺序**是创建顺序（`L0` 是 then，`L1` 是结束，`L2` 是第二个条件），
  实际执行顺序由 `br` / `condbr` 决定。

---

## 15. 新增一条语言结构时，`IrBuilder` 要改哪里

假设要加 `do { ... } while (cond);`：

1. **前端**：`TokenType` / `KeywordTable` 加 `do`；`AstType` 加语句形态；
   `Parser` 加 `parseDoStmt`；`SemanticAnalyzer` 加检查（如果需要）。
2. **IR**：`do-while` 可以用现有的 `BR` / `COND_BR` 表达，**不需要新指令**。
3. **`IrBuilder.genStmt`** 加一个分支，类似 `while`，但顺序是：

   ```
   bodyB -> condB -> (真) bodyB / (假) endB
   ```

4. **测试**：加一个 `tools/codegen_tests` 用例，跑 `--opt-diff`。

如果新结构需要新的 IR 指令：

1. `IrOp` 加枚举；
2. `IrInstruction` 加静态工厂；
3. `IrVerifier` 加检查；
4. `LlvmEmitter` / `MipsEmitter` 加映射；
5. `IrBuilder` 发射新指令。

原则：**能在现有 13 条指令上表达的，就不加新指令**；这样两个后端都不用改。

---

## 附录 A：AST 节点 → `IrBuilder` 方法

| AST 节点 / 场景 | 方法 |
|---|---|
| `CompUnit` | `build()` |
| `Decl`（全局） | `genGlobalDecl()` → `genGlobalDef()` |
| `Decl`（局部） | `genLocalDecl()` → `genLocalDef()` |
| `FuncDef` | `genFuncDef()` |
| `MainFuncDef` | `genMainFuncDef()` |
| `Block` | `genBlock()` |
| `Stmt` | `genStmt()` |
| `Stmt(kind=assign)` | 分支内 `genAddr()` + `genExpr()` + `STORE` |
| `Stmt(kind=if/while)` | 分支内 `newBlock()` + `genCond()` |
| `Stmt(kind=switch)` | `genSwitch()` |
| `Stmt(kind=printf)` | `genPrintf()` |
| `LVal` | `genLVal()` / `genAddr()` |
| `Number` | `genNumber()` |
| `UnaryExp` | `genUnary()` / `genCall()` |
| `MulExp` / `AddExp` | `genArithChain()` |
| `RelExp` / `EqExp` | `genCompareChain()` |
| `LAndExp` / `LOrExp`（值） | `genLogicalValue()` |
| `Cond`（条件） | `genCond()` |
| 常量表达式 | `ConstEvaluator.eval()` |

## 附录 B：IR 指令速查

| 指令 | 形态 | 说明 |
|---|---|---|
| `ALLOCA` | `%x = alloca T` | 只在 entry |
| `LOAD` | `%t = load T, T* p` | 从地址取值 |
| `STORE` | `store T v, T* p` | 向地址存值 |
| `GEP` | `%t = gep base, index` | 元素地址 |
| `BIN` | `%t = op T a, b` | add/sub/mul/sdiv/srem/udiv/urem |
| `ICMP` | `%t = icmp pred T a, b` | 结果 i32 0/1 |
| `ZEXT` | `%t = zext i8 a` | char → int |
| `TRUNC` | `%t = trunc i32 a` | int → char |
| `CALL` | `%t = call ret @fn(args)` | 用户/运行时 |
| `BR` | `br L` | 无条件 |
| `COND_BR` | `condbr c, L1, L2` | 条件跳转 |
| `RET` | `ret T v` | 返回 |
| `UNREACHABLE` | `unreachable` | 不可达 |

## 附录 C：建议阅读顺序

1. 本文第 1、2 节：先看 AST 和 IR 的数据形状；
2. `IrBuilder.build()` → `genGlobalDecl` → `genFuncDef` → `genBlock`；
3. `genStmt` 的 `if` / `while` 分支，对照第 8 节的 CFG；
4. `genExpr` → `genLVal` / `genArithChain` / `genCompareChain`；
5. `genCond` 和 `genLogicalValue`，理解短路；
6. 第 14 节的完整走查，把每一步和真实 IR 对上；
7. 最后看 `ConstEvaluator` 和 `IrVerifier`。
