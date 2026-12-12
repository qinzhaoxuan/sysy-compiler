package sysy.parser;

/**
 * 语法树节点类型（{@link ASTNode#nodeType}）与各类"形态"标记的常量表。
 *
 * <p>语义分析按这些常量派发检查逻辑，因此字符串只在两处使用：
 * 建节点时（{@code new ASTNode(AstType.STMT)}）和这里。不要直接写字面量，
 * 以免解析器与语义分析对不上。
 *
 * <p><b>节点结构阅读约定</b>：
 * <ul>
 *   <li>每个节点注释里的缩进树就是它的 {@code children} 结构；
 *       {@code [0]}、{@code [1]} 是 children 列表下标；</li>
 *   <li>子节点下面继续缩进的内容，是子节点自己的结构，方便在一个注释里
 *       看到相邻几层的形状；更深层可继续看对应常量的注释；</li>
 *   <li>{@code ?} 表示可选，{@code ...} 表示 0 个或多个；</li>
 *   <li>运算符（{@code + - * / %} 等）本身不建节点，只保存操作数；</li>
 *   <li>写了"字段"的节点，表示语义分析会读取这些字段。</li>
 * </ul>
 *
 * <p><b>扩展点（新增一条文法时）</b>：在这里加节点类型常量，
 * 然后在 {@code Parser} 里加对应的 parse 方法，再到 {@code SemanticAnalyzer} 里加分支。
 */
public final class AstType {

    // ==================== 节点类型（nodeType）====================

    /**
     * CompUnit -> {Decl} {FuncDef} MainFuncDef
     * <pre>
     * children（按源码顺序）：
     * ├── Decl
     * │   └─ ConstDecl | VarDecl
     * ├── FuncDef
     * │   └─ FuncType Ident '(' [FuncFParams] ')' Block
     * └── MainFuncDef
     *     └─ 'int' 'main' '(' ')' Block
     * </pre>
     */
    public static final String COMP_UNIT      = "CompUnit";

    // ---------------- 声明 ----------------

    /**
     * Decl -> ConstDecl | VarDecl
     * <pre>
     * children：[0] 二选一
     * ├── ConstDecl
     * │   └─ 'const' BType ConstDef { ',' ConstDef } ';'
     * │       ├─ [0] BType：'int' | 'char'
     * │       └─ [1..] ConstDef：Ident [ '[' ConstExp ']' ] '=' ConstInitVal
     * └── VarDecl
     *     └─ [ 'static' ] BType VarDef { ',' VarDef } ';'
     *         ├─ [0] BType：'int' | 'char'
     *         └─ [1..] VarDef：Ident [ '[' ConstExp ']' ] [ '=' InitVal ]
     * </pre>
     */
    public static final String DECL           = "Decl";

    /**
     * ConstDecl -> 'const' BType ConstDef { ',' ConstDef } ';'
     * <pre>
     * children：
     * ├── [0] BType
     * │       └─ 'int' | 'char'（字段 declType/token；无 children）
     * └── [1..] ConstDef
     *         └─ Ident [ '[' ConstExp ']' ] '=' ConstInitVal
     *             ├─ [0] ConstExp?（数组长度）
     *             │       └─ ConstExp -> AddExp
     *             └─ [1] ConstInitVal
     *                     ├─ kind=null   : [ConstExp]
     *                     ├─ kind=brace  : [ConstExp...]
     *                     └─ kind=string : token=StringConst
     * </pre>
     * <p>字段：isConst = true。
     */
    public static final String CONST_DECL     = "ConstDecl";

    /**
     * BType -> 'int' | 'char'
     * <p>children：空。
     * <p>字段：declType = "int" / "char"；token = 类型关键字。
     */
    public static final String B_TYPE         = "BType";

    /**
     * ConstDef -> Ident [ '[' ConstExp ']' ] '=' ConstInitVal
     * <pre>
     * children：
     * ├── [0] ConstExp?（仅数组时存在，表示数组长度）
     * │       └─ ConstExp -> AddExp
     * └── [1] ConstInitVal（无数组时位于 [0]）
     *         ├─ kind=null   : [ConstExp]
     *         ├─ kind=brace  : [ConstExp...]
     *         └─ kind=string : token=StringConst
     * </pre>
     * <p>字段：name/token = Ident；isArray；isConst = true。
     */
    public static final String CONST_DEF      = "ConstDef";

    /**
     * ConstInitVal -> ConstExp | '{' [ ConstExp { ',' ConstExp } ] '}' | StringConst
     * <pre>
     * children：
     * ├── kind=null   : [ConstExp]
     * ├── kind=brace  : [ConstExp...]（可以为空）
     * └── kind=string : []（token = StringConst）
     * </pre>
     */
    public static final String CONST_INIT_VAL = "ConstInitVal";

    /**
     * VarDecl -> [ 'static' ] BType VarDef { ',' VarDef } ';'
     * <pre>
     * children：
     * ├── [0] BType
     * │       └─ 'int' | 'char'（字段 declType/token；无 children）
     * └── [1..] VarDef
     *         └─ Ident [ '[' ConstExp ']' ] [ '=' InitVal ]
     *             ├─ [0] ConstExp?（数组长度）
     *             │       └─ ConstExp -> AddExp
     *             └─ [1] InitVal?（有 '=' 时）
     *                     ├─ kind=null   : [Exp]
     *                     ├─ kind=brace  : [Exp...]
     *                     └─ kind=string : token=StringConst
     * </pre>
     * <p>字段：isStatic。
     */
    public static final String VAR_DECL       = "VarDecl";

    /**
     * VarDef -> Ident [ '[' ConstExp ']' ] [ '=' InitVal ]
     * <pre>
     * children（均可不存在；下标按实际存在情况顺延）：
     * ├── ConstExp?（数组长度）
     * │       └─ ConstExp -> AddExp
     * └── InitVal?（有 '=' 时；若没有数组长度则位于 [0]）
     *         ├─ kind=null   : [Exp]
     *         ├─ kind=brace  : [Exp...]
     *         └─ kind=string : token=StringConst
     * </pre>
     * <p>字段：name/token = Ident；isArray。
     */
    public static final String VAR_DEF        = "VarDef";

    /**
     * InitVal -> Exp | '{' [ Exp { ',' Exp } ] '}' | StringConst
     * <pre>
     * children：
     * ├── kind=null   : [Exp]
     * ├── kind=brace  : [Exp...]（可以为空）
     * └── kind=string : []（token = StringConst）
     * </pre>
     */
    public static final String INIT_VAL       = "InitVal";

    // ---------------- 函数 ----------------

    /**
     * FuncDef -> FuncType Ident '(' [FuncFParams] ')' Block
     * <pre>
     * children：
     * ├── [0] FuncType
     * │       └─ 'void' | 'int' | 'char'（字段 declType/token）
     * ├── [1] FuncFParams?（仅当有形参）
     * │       └─ [0..] FuncFParam：BType Ident [ '[' ']' ]
     * │               └─ [0] BType：'int' | 'char'
     * └── 最后 Block（有形参时 [2]，无形参时 [1]）
     *         └─ [0..] BlockItem：Decl | Stmt
     * </pre>
     * <p>字段：declType = 返回类型；name/token = 函数名 Ident。
     */
    public static final String FUNC_DEF       = "FuncDef";

    /**
     * MainFuncDef -> 'int' 'main' '(' ')' Block
     * <pre>
     * children：
     * └── [0] Block
     *         └─ [0..] BlockItem：Decl | Stmt
     * </pre>
     * <p>字段：token = 'int' 记号（解析前记录）；没有 name/declType。
     */
    public static final String MAIN_FUNC_DEF  = "MainFuncDef";

    /**
     * FuncType -> 'void' | 'int' | 'char'
     * <p>children：空。
     * <p>字段：declType；token = 类型关键字。
     */
    public static final String FUNC_TYPE      = "FuncType";

    /**
     * FuncFParams -> FuncFParam { ',' FuncFParam }
     * <pre>
     * children：
     * └── [0..] FuncFParam：BType Ident [ '[' ']' ]
     *         └─ [0] BType：'int' | 'char'
     * </pre>
     */
    public static final String FUNC_F_PARAMS  = "FuncFParams";

    /**
     * FuncFParam -> BType Ident [ '[' ']' ]
     * <pre>
     * children：
     * └── [0] BType：'int' | 'char'
     * </pre>
     * <p>字段：declType = 基本类型；name/token = Ident；
     * isArray = true 表示数组形参（形参类型为 int[] / char[]）。
     */
    public static final String FUNC_F_PARAM   = "FuncFParam";

    // ---------------- 语句 ----------------

    /**
     * Block -> '{' { BlockItem } '}'
     * <pre>
     * children：
     * └── [0..] BlockItem
     *         └─ Decl | Stmt
     * </pre>
     * <p>字段：token = '{' 记号；endLine = '}' 所在行（供 g 类错误定位）。
     */
    public static final String BLOCK          = "Block";

    /**
     * BlockItem -> Decl | Stmt
     * <pre>
     * children：
     * └── [0] Decl 或 Stmt
     * </pre>
     */
    public static final String BLOCK_ITEM     = "BlockItem";

    /**
     * 语句节点。具体结构由 kind 区分：
     * <pre>
     * kind = assign   : LVal '=' Exp ';'
     *                   children = [LVal, Exp]
     * ├── LVal -> Ident [ '[' Exp ']' ]
     * └── Exp  -> AddExp
     *
     * kind = if       : 'if' '(' Cond ')' Stmt ['else' Stmt]
     *                   children = [Cond, Stmt] 或 [Cond, Stmt, Stmt]
     * ├── Cond -> LOrExp
     * └── Stmt -> 递归（本节点）
     *
     * kind = while    : 'while' '(' Cond ')' Stmt
     *                   children = [Cond, Stmt]
     *
     * kind = switch   : 'switch' '(' Exp ')' '{' {CaseStmt} '}'
     *                   children = [Exp, CaseStmt...]
     * └── CaseStmt -> 'case' Number ':' {Stmt} | 'default' ':' {Stmt}
     *
     * kind = break    : 'break' ';'
     *                   children = []
     *
     * kind = continue : 'continue' ';'
     *                   children = []
     *
     * kind = return   : 'return' [Exp] ';'
     *                   children = [] 或 [Exp]
     *
     * kind = printf   : 'printf' '(' StringConst {',' Exp} ')' ';'
     *                   children = [Exp...]（格式串在 formatStr，不是子节点）
     *
     * kind = null     : Block
     *                   children = [Block]
     * └── Block -> '{' {BlockItem} '}'
     *
     * kind = null     : [Exp] ';'
     *                   children = [] 或 [Exp]
     * </pre>
     * <p>字段：kind = 语句种类；token 仅 break/continue/return/printf 设置，
     * 用于报错定位；printf 另用 formatStr 保存格式串。
     */
    public static final String STMT           = "Stmt";

    /**
     * CaseStmt -> 'case' Number ':' { Stmt } | 'default' ':' { Stmt }
     * <pre>
     * children：
     * ├── kind=case    : [0] Number，[1..] Stmt
     * │       └─ Number -> IntConst | CharConst
     * └── kind=default : [0..] Stmt
     * </pre>
     * <p>字段：kind；token = 'case' / 'default' 关键字。
     */
    public static final String CASE_STMT      = "CaseStmt";

    // ---------------- 表达式 ----------------

    /**
     * Exp -> AddExp
     * <pre>
     * children：
     * └── [0] AddExp -> MulExp { ('+' | '-') MulExp }
     *         └─ MulExp -> UnaryExp { ('*' | '/' | '%') UnaryExp }
     *                 └─ UnaryExp -> PrimaryExp | Ident '(' [FuncRParams] ')'
     *                              | UnaryOp UnaryExp | '(' BType ')' UnaryExp
     * </pre>
     */
    public static final String EXP            = "Exp";

    /**
     * ConstExp -> AddExp
     * <pre>
     * children：
     * └── [0] AddExp -> MulExp { ('+' | '-') MulExp }
     *         └─ MulExp -> UnaryExp { ('*' | '/' | '%') UnaryExp }
     *                 └─ UnaryExp -> PrimaryExp | Ident '(' [FuncRParams] ')'
     *                              | UnaryOp UnaryExp | '(' BType ')' UnaryExp
     * </pre>
     */
    public static final String CONST_EXP      = "ConstExp";

    /**
     * Cond -> LOrExp
     * <pre>
     * children：
     * └── [0] LOrExp -> LAndExp { '||' LAndExp }
     *         └─ LAndExp -> EqExp { '&&' EqExp }
     *                 └─ EqExp -> RelExp { ('==' | '!=') RelExp }
     *                         └─ RelExp -> AddExp { ('<' | '>' | '<=' | '>=') AddExp }
     * </pre>
     */
    public static final String COND           = "Cond";

    /**
     * LVal -> Ident [ '[' Exp ']' ]
     * <pre>
     * children：
     * ├── 无下标：[]
     * └── 有下标：[Exp]
     *         └─ Exp -> AddExp
     * </pre>
     * <p>字段：name/token = Ident。
     */
    public static final String L_VAL          = "LVal";

    /**
     * PrimaryExp -> '(' Exp ')' | LVal | Number
     * <pre>
     * children：[0] 三选一
     * ├── '(' Exp ')' : [Exp]
     * ├── LVal        : LVal -> Ident [ '[' Exp ']' ]
     * └── Number      : Number -> IntConst | CharConst
     * </pre>
     */
    public static final String PRIMARY_EXP    = "PrimaryExp";

    /**
     * Number -> IntConst | CharConst
     * <p>children：空。
     * <p>字段：token = IntConst 或 CharConst。
     */
    public static final String NUMBER         = "Number";

    /**
     * UnaryExp -> PrimaryExp | Ident '(' [FuncRParams] ')' | UnaryOp UnaryExp
     *           | '(' BType ')' UnaryExp
     * <pre>
     * children（四种形态）：
     * ├── PrimaryExp
     * │       └─ '(' Exp ')' | LVal | Number
     * ├── Ident '(' [FuncRParams] ')'（函数调用；字段 name/token = 函数名）
     * │       └─ [FuncRParams]?：FuncRParams -> Exp { ',' Exp }
     * ├── UnaryOp UnaryExp（单目运算）
     * │       ├─ [0] UnaryOp -> '+' | '-' | '!'
     * │       └─ [1] UnaryExp（递归）
     * └── '(' BType ')' UnaryExp（显式类型转换）
     *         ├─ [0] BType -> 'int' | 'char'
     *         └─ [1] UnaryExp（递归）
     * </pre>
     */
    public static final String UNARY_EXP      = "UnaryExp";

    /**
     * UnaryOp -> '+' | '-' | '!'
     * <p>children：空。
     * <p>字段：token = 运算符。
     */
    public static final String UNARY_OP       = "UnaryOp";

    /**
     * FuncRParams -> Exp { ',' Exp }
     * <pre>
     * children：
     * └── [0..] Exp -> AddExp
     * </pre>
     */
    public static final String FUNC_R_PARAMS  = "FuncRParams";

    /**
     * MulExp -> UnaryExp { ('*' | '/' | '%') UnaryExp }
     * <pre>
     * children：
     * └── [0..] UnaryExp
     *         └─ PrimaryExp | Ident '(' [FuncRParams] ')' | UnaryOp UnaryExp
     *            | '(' BType ')' UnaryExp
     * </pre>
     */
    public static final String MUL_EXP        = "MulExp";

    /**
     * AddExp -> MulExp { ('+' | '-') MulExp }
     * <pre>
     * children：
     * └── [0..] MulExp
     *         └─ UnaryExp { ('*' | '/' | '%') UnaryExp }
     * </pre>
     */
    public static final String ADD_EXP        = "AddExp";

    /**
     * RelExp -> AddExp { ('<' | '>' | '<=' | '>=') AddExp }
     * <pre>
     * children：
     * └── [0..] AddExp
     *         └─ MulExp { ('+' | '-') MulExp }
     * </pre>
     */
    public static final String REL_EXP        = "RelExp";

    /**
     * EqExp -> RelExp { ('==' | '!=') RelExp }
     * <pre>
     * children：
     * └── [0..] RelExp
     *         └─ AddExp { ('<' | '>' | '<=' | '>=') AddExp }
     * </pre>
     */
    public static final String EQ_EXP         = "EqExp";

    /**
     * LAndExp -> EqExp { '&&' EqExp }
     * <pre>
     * children：
     * └── [0..] EqExp
     *         └─ RelExp { ('==' | '!=') RelExp }
     * </pre>
     */
    public static final String L_AND_EXP      = "LAndExp";

    /**
     * LOrExp -> LAndExp { '||' LAndExp }
     * <pre>
     * children：
     * └── [0..] LAndExp
     *         └─ EqExp { '&&' EqExp }
     * </pre>
     */
    public static final String L_OR_EXP       = "LOrExp";

    // ==================== 语句种类（Stmt.kind）====================

    public static final class StmtKind {
        /** LVal '=' Exp ';'；children = [LVal, Exp] */
        public static final String ASSIGN   = "assign";
        /** 'if' '(' Cond ')' Stmt ['else' Stmt]；children = [Cond, Stmt] 或 [Cond, Stmt, Stmt] */
        public static final String IF       = "if";
        /** 'while' '(' Cond ')' Stmt；children = [Cond, Stmt] */
        public static final String WHILE    = "while";
        /** 'switch' '(' Exp ')' '{' {CaseStmt} '}'；children = [Exp, CaseStmt...] */
        public static final String SWITCH   = "switch";
        /** 'break' ';'；children = []，token = 'break' */
        public static final String BREAK    = "break";
        /** 'continue' ';'；children = []，token = 'continue' */
        public static final String CONTINUE = "continue";
        /** 'return' [Exp] ';'；children = [] 或 [Exp]，token = 'return' */
        public static final String RETURN   = "return";
        /** 'printf' '(' StringConst {',' Exp} ')' ';'；children = [Exp...]，格式串在 formatStr */
        public static final String PRINTF   = "printf";
        // 其余语句（Block、[Exp] ';'）不加标记，kind 为 null

        private StmtKind() {
        }
    }

    // ==================== Case 分支种类（CaseStmt.kind）====================

    public static final class CaseKind {
        /** 'case' Number ':' { Stmt }；children = [Number, Stmt...] */
        public static final String CASE    = "case";
        /** 'default' ':' { Stmt }；children = [Stmt...] */
        public static final String DEFAULT = "default";

        private CaseKind() {
        }
    }

    // ==================== 初值形态（InitVal/ConstInitVal.kind）====================

    public static final class InitKind {
        /** '{' [Exp {',' Exp}] '}'；children = 元素列表，可以为空。
         * 元素节点在 ConstInitVal 下是 ConstExp，在 InitVal 下是 Exp。 */
        public static final String BRACE  = "brace";
        /** StringConst；children = 空，token = StringConst */
        public static final String STRING = "string";
        // 单个表达式初值不加标记，kind 为 null

        private InitKind() {
        }
    }

    private AstType() {
    }
}
