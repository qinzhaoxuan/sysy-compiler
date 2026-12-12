package sysy.parser;

import sysy.common.Diagnostics;
import sysy.common.ErrorCode;
import sysy.lexer.Token;
import sysy.lexer.TokenType;

import java.util.ArrayList;
import java.util.List;

/**
 * 语法分析器（递归下降）：每个非终结符对应一个 parseXxx 方法，方法上方注明所用产生式。
 *
 * <p>错误处理只涉及 i / j / k 三类，行号规则见文法说明"特别说明"第 1 条
 * （报"缺少某终结符"时，行号取该终结符前一个记号所在行）：
 * <ul>
 *   <li>{@link #expect} 失败即报对应的 i / j / k，且不消费当前记号；</li>
 *   <li>可选成分（[FuncFParams]、[FuncRParams]、return 的 [Exp] 等）先看首记号能否开启
 *       该成分，不能开启就不解析，交给后续 expect 报错——否则会把后面的 '}'、';'
 *       当成表达式吃掉，产生连锁的多余报错（详见 {@link #canStartExp()}）；</li>
 *   <li>整条语句/声明级的出错恢复都遵守"至多消费一个记号"的规则，保证不会带偏后续行。</li>
 * </ul>
 *
 * <p><b>扩展点（新增一条文法时）</b>
 * <ol>
 *   <li>终结符：{@link TokenType}、{@link sysy.lexer.KeywordTable}、{@link sysy.lexer.OperatorTable}；</li>
 *   <li>节点类型：{@link AstType}；</li>
 *   <li>本类：照抄相邻产生式的 parseXxx，挂到调用它的父产生式里；</li>
 *   <li>语义检查：{@link sysy.semantic.SemanticAnalyzer} 加分支（不需要检查就跳过）；</li>
 *   <li>回归验证：tools/mutation_sweep.py 扫一遍"删单个终结符"，确认错误恢复没被破坏。</li>
 * </ol>
 */
public class Parser {

    /** 语法分析实验阶段用的打印输出（"<MulExp>" 这类记号流），当前阶段不写出文件。 */
    private final List<String> output;
    private final List<Token> tokens;
    private final Diagnostics diagnostics;
    private int pos;

    public Parser(List<Token> tokens, Diagnostics diagnostics) {
        this.tokens = tokens;
        this.diagnostics = diagnostics;
        this.pos = 0;
        this.output = new ArrayList<>();
    }

    public List<String> getOutput() { return output; }

    // ==================== 记号访问与错误上报 ====================

    private Token peek() { return pos < tokens.size() ? tokens.get(pos) : null; }

    private boolean atEnd() { return pos >= tokens.size(); }

    private Token next() {
        if (pos < tokens.size()) {
            Token t = tokens.get(pos++);
            output.add(t.getType() + " " + t.getValue());
            return t;
        }
        return null;
    }

    private boolean check(String type) {
        return pos < tokens.size() && tokens.get(pos).getType().equals(type);
    }

    private boolean checkNext(String type) {
        return pos + 1 < tokens.size() && tokens.get(pos + 1).getType().equals(type);
    }

    // 当前 token 能否作为表达式的首 token。
    // 用于可选 Exp 的恢复判断：当出错处是 '}' ';' ')' 这类不能开启表达式的 token 时，
    // 不能当作"这里有 Exp"去解析，否则会把后面的 '}' 等当作表达式吃掉，
    // 造成连锁错误（多项报错、错误行号也跑偏）。
    private boolean canStartExp() {
        return check(TokenType.PLUS) || check(TokenType.MINU) || check(TokenType.NOT) || check(TokenType.LPARENT)
                || check(TokenType.IDENFR) || check(TokenType.INTCON) || check(TokenType.CHARCON);
    }

    private int curLine() {
        if (pos < tokens.size()) return tokens.get(pos).getLineNum();
        if (pos > 0) return tokens.get(pos - 1).getLineNum();
        return 1;
    }

    private int prevLine() {
        if (pos > 0) return tokens.get(pos - 1).getLineNum();
        return 1;
    }

    /** 取下一个记号；不是期望类型就报错（不消费）并返回 null。 */
    private Token expect(String type, ErrorCode errorCode) {
        if (check(type)) return next();
        diagnostics.addParser(prevLine(), errorCode);
        return null;
    }

    /** 遇到无法解析的记号：按 j 上报（这些产生式在错误表中只对应 j）。 */
    private void addError(ErrorCode code) {
        diagnostics.addParser(curLine(), code);
    }

    private void emit(String name) {
        output.add("<" + name + ">");
    }

    // ==================================================================
    // 文法规则：方法顺序与文法一致（编译单元 → 声明 → 函数 → 语句 → 表达式）
    // 方法上方注释即对应的产生式，行尾标出该产生式在错误表里对应的错误码
    // ==================================================================

    // CompUnit -> {Decl} {FuncDef} MainFuncDef
    public ASTNode parseCompUnit() {
        ASTNode node = new ASTNode(AstType.COMP_UNIT);
        while (!atEnd()) {
            int oldPos = pos;
            if (check(TokenType.INTTK) && checkNext(TokenType.MAINTK)) {
                node.addChild(parseMainFuncDef());
                break;
            }
            if (check(TokenType.CONSTTK) || check(TokenType.INTTK) || check(TokenType.CHARTK) || check(TokenType.STATICTK) || check(TokenType.VOIDTK)) {
                if (isFuncDef()) {
                    node.addChild(parseFuncDef());
                } else {
                    node.addChild(parseDecl());
                }
            } else {
                addError(ErrorCode.MISSING_RPARENT);
                next();
            }
            if (pos == oldPos) {
                addError(ErrorCode.MISSING_RPARENT);
                next();
            }
        }
        emit(AstType.COMP_UNIT);
        return node;
    }

    private boolean isFuncDef() {
        int saved = pos;
        try {
            if (check(TokenType.STATICTK)) return false;
            if (!(check(TokenType.VOIDTK) || check(TokenType.INTTK) || check(TokenType.CHARTK))) return false;
            pos++;
            if (!check(TokenType.IDENFR)) { pos = saved; return false; }
            pos++;
            boolean isFunc = check(TokenType.LPARENT);
            pos = saved;
            return isFunc;
        } finally {
            pos = saved;
        }
    }

    // ---------- 声明 ----------

    // Decl -> ConstDecl | VarDecl
    private ASTNode parseDecl() {
        ASTNode node = new ASTNode(AstType.DECL);
        if (check(TokenType.CONSTTK)) {
            node.addChild(parseConstDecl());
        } else {
            node.addChild(parseVarDecl());
        }
        return node;
    }

    // ConstDecl -> 'const' BType ConstDef { ',' ConstDef } ';'   语法错 i（缺 ';'）
    private ASTNode parseConstDecl() {
        ASTNode node = new ASTNode(AstType.CONST_DECL);
        node.isConst = true;
        expect(TokenType.CONSTTK, ErrorCode.MISSING_SEMICN);
        node.addChild(parseBType());       // BType
        ASTNode d1 = parseConstDef();
        d1.isConst = true;                 // 传递
        node.addChild(d1);
        while (check(TokenType.COMMA)) {
            next();
            ASTNode d = parseConstDef();
            d.isConst = true;              // 传递
            node.addChild(d);
        }
        expect(TokenType.SEMICN, ErrorCode.MISSING_SEMICN);
        emit(AstType.CONST_DECL);
        return node;
    }

    // BType -> 'int' | 'char'
    private ASTNode parseBType() {
        ASTNode node = new ASTNode(AstType.B_TYPE);
        if (check(TokenType.INTTK)) { node.declType = "int"; node.token = next(); }
        else if (check(TokenType.CHARTK)) { node.declType = "char"; node.token = next(); }
        // 缺 BType 不属于错误列表中的任何一种（k 专指缺 ']'），
        // 不在这里报错：把 token 留给调用方，由调用方报出它自己的错误码
        return node;
    }

    // ConstDef -> Ident [ '[' ConstExp ']' ] '=' ConstInitVal   语义 b；语法 k（缺 ']'）
    private ASTNode parseConstDef() {
        ASTNode node = new ASTNode(AstType.CONST_DEF);
        Token idTok = expect(TokenType.IDENFR, ErrorCode.MISSING_RBRACK);
        if (idTok != null) {
            node.name = idTok.getValue();
            node.token = idTok;
        }
        if (check(TokenType.LBRACK)) {
            node.isArray = true;
            next();
            node.addChild(parseConstExp());
            expect(TokenType.RBRACK, ErrorCode.MISSING_RBRACK);
        }
        expect(TokenType.ASSIGN, ErrorCode.MISSING_RBRACK);
        node.addChild(parseConstInitVal());
        emit(AstType.CONST_DEF);
        return node;
    }

    // ConstInitVal -> ConstExp | '{' [ ConstExp { ',' ConstExp } ] '}' | StringConst
    private ASTNode parseConstInitVal() {
        ASTNode node = new ASTNode(AstType.CONST_INIT_VAL);
        if (check(TokenType.LBRACE)) {
            next();
            node.kind = AstType.InitKind.BRACE;
            if (!check(TokenType.RBRACE)) {
                node.addChild(parseConstExp());
                while (check(TokenType.COMMA)) {
                    next();
                    node.addChild(parseConstExp());
                }
            }
            expect(TokenType.RBRACE, ErrorCode.MISSING_RBRACK);
        } else if (check(TokenType.STRCON)) {
            node.kind = AstType.InitKind.STRING;
            node.token = next();
        } else {
            node.addChild(parseConstExp());
        }
        emit(AstType.CONST_INIT_VAL);
        return node;
    }

    // VarDecl -> [ 'static' ] BType VarDef { ',' VarDef } ';'   语法错 i（缺 ';'）
    private ASTNode parseVarDecl() {
        ASTNode node = new ASTNode(AstType.VAR_DECL);
        if (check(TokenType.STATICTK)) { node.isStatic = true; next(); }
        node.addChild(parseBType());
        node.addChild(parseVarDef());
        while (check(TokenType.COMMA)) {
            next();
            node.addChild(parseVarDef());
        }
        expect(TokenType.SEMICN, ErrorCode.MISSING_SEMICN);
        emit(AstType.VAR_DECL);
        return node;
    }

    // VarDef -> Ident [ '[' ConstExp ']' ] | Ident [ '[' ConstExp ']' ] '=' InitVal   语义 b；语法 k
    private ASTNode parseVarDef() {
        ASTNode node = new ASTNode(AstType.VAR_DEF);
        Token idTok = expect(TokenType.IDENFR, ErrorCode.MISSING_RBRACK);
        if (idTok != null) {
            node.name = idTok.getValue();
            node.token = idTok;
        }
        if (check(TokenType.LBRACK)) {
            node.isArray = true;
            next();
            node.addChild(parseConstExp());
            expect(TokenType.RBRACK, ErrorCode.MISSING_RBRACK);
        }
        if (check(TokenType.ASSIGN)) {
            next();
            node.addChild(parseInitVal());
        }
        emit(AstType.VAR_DEF);
        return node;
    }

    // InitVal -> Exp | '{' [ Exp { ',' Exp } ] '}' | StringConst
    private ASTNode parseInitVal() {
        ASTNode node = new ASTNode(AstType.INIT_VAL);
        if (check(TokenType.LBRACE)) {
            next();
            node.kind = AstType.InitKind.BRACE;
            if (!check(TokenType.RBRACE)) {
                node.addChild(parseExp());
                while (check(TokenType.COMMA)) {
                    next();
                    node.addChild(parseExp());
                }
            }
            expect(TokenType.RBRACE, ErrorCode.MISSING_RBRACK);
        } else if (check(TokenType.STRCON)) {
            node.kind = AstType.InitKind.STRING;
            node.token = next();
        } else {
            node.addChild(parseExp());
        }
        emit(AstType.INIT_VAL);
        return node;
    }

    // ---------- 函数 ----------

    // FuncDef -> FuncType Ident '(' [FuncFParams] ')' Block   语义 b/e/g；语法 j（缺 ')'）
    private ASTNode parseFuncDef() {
        ASTNode node = new ASTNode(AstType.FUNC_DEF);
        ASTNode ft = parseFuncType();
        node.declType = ft.declType;   // 保存返回类型
        node.addChild(ft);
        Token idTok = expect(TokenType.IDENFR, ErrorCode.MISSING_RPARENT);
        if (idTok != null) { node.name = idTok.getValue(); node.token = idTok; }
        expect(TokenType.LPARENT, ErrorCode.MISSING_RPARENT);
        // 只有确实以 BType 开头才解析形参表；否则（如缺 ')' 时下一个是 '{'）交给
        // 下面的 expect(RPARENT) 报 j，避免在形参表里产生多余的 k 错误
        if (check(TokenType.INTTK) || check(TokenType.CHARTK)) {
            node.addChild(parseFuncFParams());
        }
        expect(TokenType.RPARENT, ErrorCode.MISSING_RPARENT);
        node.addChild(parseBlock());
        emit(AstType.FUNC_DEF);
        return node;
    }

    // MainFuncDef -> 'int' 'main' '(' ')' Block   语义 g；语法 j
    private ASTNode parseMainFuncDef() {
        ASTNode node = new ASTNode(AstType.MAIN_FUNC_DEF);
        node.token = peek(); // 记录 main 位置
        expect(TokenType.INTTK, ErrorCode.MISSING_RPARENT);
        expect(TokenType.MAINTK, ErrorCode.MISSING_RPARENT);
        expect(TokenType.LPARENT, ErrorCode.MISSING_RPARENT);
        expect(TokenType.RPARENT, ErrorCode.MISSING_RPARENT);
        node.addChild(parseBlock());
        emit(AstType.MAIN_FUNC_DEF);
        return node;
    }

    // FuncType -> 'void' | 'int' | 'char'
    private ASTNode parseFuncType() {
        ASTNode node = new ASTNode(AstType.FUNC_TYPE);
        if (check(TokenType.VOIDTK)) { node.declType = "void"; next(); }
        else if (check(TokenType.INTTK)) { node.declType = "int"; next(); }
        else if (check(TokenType.CHARTK)) { node.declType = "char"; next(); }
        else addError(ErrorCode.MISSING_RPARENT);
        emit(AstType.FUNC_TYPE);
        return node;
    }

    // FuncFParams -> FuncFParam { ',' FuncFParam }
    private ASTNode parseFuncFParams() {
        ASTNode node = new ASTNode(AstType.FUNC_F_PARAMS);
        node.addChild(parseFuncFParam());
        while (check(TokenType.COMMA)) {
            next();
            node.addChild(parseFuncFParam());
        }
        emit(AstType.FUNC_F_PARAMS);
        return node;
    }

    // FuncFParam -> BType Ident ['[' ']']   语义 b（形参重名）；语法 k
    private ASTNode parseFuncFParam() {
        ASTNode node = new ASTNode(AstType.FUNC_F_PARAM);
        ASTNode bt = parseBType();
        node.declType = bt.declType;
        node.addChild(bt);
        Token idTok = expect(TokenType.IDENFR, ErrorCode.MISSING_RBRACK);
        if (idTok != null) { node.name = idTok.getValue(); node.token = idTok; }
        if (check(TokenType.LBRACK)) {
            node.isArray = true;
            next();
            expect(TokenType.RBRACK, ErrorCode.MISSING_RBRACK);
        }
        emit(AstType.FUNC_F_PARAM);
        return node;
    }

    // ---------- 语句块与语句 ----------

    // Block -> '{' { BlockItem } '}'
    private ASTNode parseBlock() {
        ASTNode node = new ASTNode(AstType.BLOCK);
        node.token = peek();               // ← 加这一行
        expect(TokenType.LBRACE, ErrorCode.MISSING_RPARENT);
        while (!check(TokenType.RBRACE) && !atEnd()) {
            int oldPos = pos;
            node.addChild(parseBlockItem());
            if (pos == oldPos) {
                addError(ErrorCode.MISSING_RPARENT);
                next();
            }
        }
        Token rb = expect(TokenType.RBRACE, ErrorCode.MISSING_RPARENT);
        node.endLine = (rb != null) ? rb.getLineNum() : prevLine();   // g 错误报 '}' 所在行
        emit(AstType.BLOCK);
        return node;
    }

    // BlockItem -> Decl | Stmt
    private ASTNode parseBlockItem() {
        ASTNode node = new ASTNode(AstType.BLOCK_ITEM);
        if (check(TokenType.CONSTTK) || check(TokenType.INTTK) || check(TokenType.CHARTK) || check(TokenType.STATICTK)) {
            node.addChild(parseDecl());
        } else {
            node.addChild(parseStmt());
        }
        return node;
    }

    // Stmt -> LVal '=' Exp ';' | [Exp] ';' | Block | 'if' '(' Cond ')' Stmt ['else' Stmt]
    //       | 'while' '(' Cond ')' Stmt | 'switch' '(' Exp ')' '{' {CaseStmt} '}' | 'break' ';'
    //       | 'continue' ';' | 'return' [Exp] ';' | 'printf' '(' StringConst {',' Exp} ')' ';'
    // 语义 e/f/h/l/m；语法 i/j
    private ASTNode parseStmt() {
        ASTNode node = new ASTNode(AstType.STMT);
        if (check(TokenType.LBRACE)) {
            node.addChild(parseBlock());
        } else if (check(TokenType.IFTK)) {
            node.kind = AstType.StmtKind.IF;           // 标记语句种类，供语义分析识别
            next();
            expect(TokenType.LPARENT, ErrorCode.MISSING_RPARENT);
            node.addChild(parseCond());
            expect(TokenType.RPARENT, ErrorCode.MISSING_RPARENT);
            node.addChild(parseStmt());
            if (check(TokenType.ELSETK)) {
                next();
                node.addChild(parseStmt());
            }
        } else if (check(TokenType.WHILETK)) {
            node.kind = AstType.StmtKind.WHILE;
            next();
            expect(TokenType.LPARENT, ErrorCode.MISSING_RPARENT);
            node.addChild(parseCond());
            expect(TokenType.RPARENT, ErrorCode.MISSING_RPARENT);
            node.addChild(parseStmt());
        } else if (check(TokenType.SWITCHTK)) {
            node.kind = AstType.StmtKind.SWITCH;
            next();
            expect(TokenType.LPARENT, ErrorCode.MISSING_RPARENT);
            node.addChild(parseExp());
            expect(TokenType.RPARENT, ErrorCode.MISSING_RPARENT);
            expect(TokenType.LBRACE, ErrorCode.MISSING_RPARENT);
            while (check(TokenType.CASETK) || check(TokenType.DEFAULTTK)) {
                node.addChild(parseCaseStmt());
            }
            expect(TokenType.RBRACE, ErrorCode.MISSING_RPARENT);
        } else if (check(TokenType.BREAKTK)) {
            node.kind = AstType.StmtKind.BREAK;
            node.token = next();         // 记录 break 的位置，供 m 错误定位
            expect(TokenType.SEMICN, ErrorCode.MISSING_SEMICN);
        } else if (check(TokenType.CONTINUETK)) {
            node.kind = AstType.StmtKind.CONTINUE;
            node.token = next();         // 记录 continue 的位置，供 m 错误定位
            expect(TokenType.SEMICN, ErrorCode.MISSING_SEMICN);
        } else if (check(TokenType.RETURNTK)) {
            Token retTok = next();       // ← 把 next() 的返回值接住
            node.token = retTok;         // ← 记录 return 的位置
            node.kind = AstType.StmtKind.RETURN;       // ← 用 btype 字段打标记，方便语义分析识别
            // 只有下一个 token 能开启表达式才去解析 Exp；否则（如 `return` 缺分号时
            // 后面紧跟 '}'）直接按"无返回值的 return 缺分号"报 i，
            // 否则会把 '}' 当表达式吃掉，导致后续整段代码连锁报错
            if (!check(TokenType.SEMICN) && canStartExp()) {
                node.addChild(parseExp());
            }
            expect(TokenType.SEMICN, ErrorCode.MISSING_SEMICN);
        } else if (check(TokenType.PRINTFTK)) {
            node.kind = AstType.StmtKind.PRINTF;
            node.token = next();         // 记录 printf 的位置，供 l/e 错误定位
            // 注：printf 里缺 ')' 仍按 j 报（j 的对应文法里列了 Stmt，printf 是 Stmt 的产生式）；
            // l 只表示"格式字符与表达式个数不匹配"，与括号缺失无关。
            expect(TokenType.LPARENT, ErrorCode.MISSING_RPARENT);
            if (check(TokenType.STRCON)) {
                node.formatStr = peek().getValue();   // 记录格式串，检查格式符与实参
                next();
            } else {
                addError(ErrorCode.PRINTF_COUNT);
            }
            while (check(TokenType.COMMA)) {
                next();
                node.addChild(parseExp());
            }
            expect(TokenType.RPARENT, ErrorCode.MISSING_RPARENT);
            expect(TokenType.SEMICN, ErrorCode.MISSING_SEMICN);
        } else {
            // 语句以 Ident 开头时可能是"赋值"或"表达式语句"（函数调用、数组元素等），
            // 先按赋值试一遍，不是赋值就整体退回（记号位置、已产出的输出、已报的错误一起撤）
            int savedPos = pos;
            int savedOut = output.size();
            int savedErr = diagnostics.parserMark();
            ASTNode lval = parseLVal();
            if (check(TokenType.ASSIGN)) {
                next();
                node.kind = AstType.StmtKind.ASSIGN;
                node.addChild(lval);
                node.addChild(parseExp());
                expect(TokenType.SEMICN, ErrorCode.MISSING_SEMICN);
            } else {
                pos = savedPos;
                while (output.size() > savedOut) output.remove(output.size() - 1);
                diagnostics.parserRollbackTo(savedErr);
                if (!check(TokenType.SEMICN) && canStartExp()) {
                    node.addChild(parseExp());
                }
                expect(TokenType.SEMICN, ErrorCode.MISSING_SEMICN);
            }
        }
        emit(AstType.STMT);
        return node;
    }

    // CaseStmt -> 'case' Number ':' { Stmt } | 'default' ':' { Stmt }   语义 e/n；语法 j
    private ASTNode parseCaseStmt() {
        ASTNode node = new ASTNode(AstType.CASE_STMT);
        if (check(TokenType.CASETK)) {
            node.kind = AstType.CaseKind.CASE;
            node.token = next();         // 记录 'case' 位置，供 n/e 错误定位
            node.addChild(parseNumber());
            expect(TokenType.COLON, ErrorCode.MISSING_RPARENT);
        } else if (check(TokenType.DEFAULTTK)) {
            node.kind = AstType.CaseKind.DEFAULT;
            node.token = next();         // 记录 'default' 位置，供 n 错误定位
            expect(TokenType.COLON, ErrorCode.MISSING_RPARENT);
        } else {
            addError(ErrorCode.MISSING_RPARENT);
        }
        while (!check(TokenType.CASETK) && !check(TokenType.DEFAULTTK) && !check(TokenType.RBRACE) && !atEnd()) {
            int oldPos = pos;
            node.addChild(parseStmt());
            if (pos == oldPos) {
                addError(ErrorCode.MISSING_RPARENT);
                next();
            }
        }
        emit(AstType.CASE_STMT);
        return node;
    }

    // ---------- 表达式（按优先级从低到高互相调用）----------

    // Exp -> AddExp
    private ASTNode parseExp() {
        ASTNode node = new ASTNode(AstType.EXP);
        node.addChild(parseAddExp());
        emit(AstType.EXP);
        return node;
    }

    // Cond -> LOrExp
    private ASTNode parseCond() {
        ASTNode node = new ASTNode(AstType.COND);
        node.addChild(parseLOrExp());
        emit(AstType.COND);
        return node;
    }

    // LVal -> Ident ['[' Exp ']']   语义 c；语法 k
    private ASTNode parseLVal() {
        ASTNode node = new ASTNode(AstType.L_VAL);
        Token idTok = expect(TokenType.IDENFR, ErrorCode.UNDEFINED_NAME);
        if (idTok != null) {
            node.name = idTok.getValue();
            node.token = idTok;
        }
        if (check(TokenType.LBRACK)) {
            next();
            node.addChild(parseExp());
            expect(TokenType.RBRACK, ErrorCode.MISSING_RBRACK);
        }
        emit(AstType.L_VAL);
        return node;
    }

    // PrimaryExp -> '(' Exp ')' | LVal | Number   语法 j（缺 ')'）
    private ASTNode parsePrimaryExp() {
        ASTNode node = new ASTNode(AstType.PRIMARY_EXP);
        if (check(TokenType.LPARENT)) {
            next();
            node.addChild(parseExp());
            expect(TokenType.RPARENT, ErrorCode.MISSING_RPARENT);
        } else if (check(TokenType.IDENFR)) {
            node.addChild(parseLVal());
        } else if (check(TokenType.INTCON) || check(TokenType.CHARCON)) {
            node.addChild(parseNumber());
        } else {
            addError(ErrorCode.MISSING_RPARENT);
            next();
        }
        emit(AstType.PRIMARY_EXP);
        return node;
    }

    // Number -> IntConst | CharConst
    private ASTNode parseNumber() {
        ASTNode node = new ASTNode(AstType.NUMBER);
        if (check(TokenType.INTCON) || check(TokenType.CHARCON)) {
            node.token = next();           // 记录常量 token，供 switch-case 类型/重复值检查
        } else {
            addError(ErrorCode.MISSING_RPARENT);
            next();
        }
        emit(AstType.NUMBER);
        return node;
    }

    // UnaryExp -> PrimaryExp | Ident '(' [FuncRParams] ')' | UnaryOp UnaryExp | '(' BType ')' UnaryExp
    // 语义 c（未定义）/ d（实参个数）/ e（类型、函数与变量误用）；语法 j（缺 ')'）
    private ASTNode parseUnaryExp() {
        ASTNode node = new ASTNode(AstType.UNARY_EXP);
        if (check(TokenType.PLUS) || check(TokenType.MINU) || check(TokenType.NOT)) {
            node.addChild(parseUnaryOp());
            node.addChild(parseUnaryExp());
        } else if (check(TokenType.LPARENT) && (checkNext(TokenType.INTTK) || checkNext(TokenType.CHARTK))) {
            next();
            node.addChild(parseBType());
            expect(TokenType.RPARENT, ErrorCode.MISSING_RPARENT);
            node.addChild(parseUnaryExp());
        } else if (check(TokenType.IDENFR) && checkNext(TokenType.LPARENT)) {
            Token idTok = next();          // 记录被调用函数名，供语义分析检查 c/d/e
            node.name = idTok.getValue();
            node.token = idTok;
            next();                        // '('
            // 同理：实参表必须以能开启表达式的 token 开头；缺 ')' 时（如 f(; ）只报 j
            if (!check(TokenType.RPARENT) && canStartExp()) {
                node.addChild(parseFuncRParams());
            }
            expect(TokenType.RPARENT, ErrorCode.MISSING_RPARENT);
        } else {
            node.addChild(parsePrimaryExp());
        }
        emit(AstType.UNARY_EXP);
        return node;
    }

    // UnaryOp -> '+' | '-' | '!'
    private ASTNode parseUnaryOp() {
        ASTNode node = new ASTNode(AstType.UNARY_OP);
        if (check(TokenType.PLUS) || check(TokenType.MINU) || check(TokenType.NOT)) {
            node.token = next();
        }
        emit(AstType.UNARY_OP);
        return node;
    }

    // FuncRParams -> Exp { ',' Exp }
    private ASTNode parseFuncRParams() {
        ASTNode node = new ASTNode(AstType.FUNC_R_PARAMS);
        node.addChild(parseExp());
        while (check(TokenType.COMMA)) {
            next();
            node.addChild(parseExp());
        }
        emit(AstType.FUNC_R_PARAMS);
        return node;
    }

    // MulExp -> UnaryExp | MulExp ('*' | '/' | '%') UnaryExp
    // 每次应用左递归产生式时都输出一次 <MulExp>
    private ASTNode parseMulExp() {
        ASTNode node = new ASTNode(AstType.MUL_EXP);
        node.addChild(parseUnaryExp());
        emit(AstType.MUL_EXP);
        while (check(TokenType.MULT) || check(TokenType.DIV) || check(TokenType.MOD)) {
            node.opTokens.add(next());      // 记录运算符：中端生成 IR 需要知道是 * / %
            node.addChild(parseUnaryExp());
            emit(AstType.MUL_EXP);
        }
        return node;
    }

    // AddExp -> MulExp | AddExp ('+' | '-') MulExp
    // 每次应用左递归产生式时都输出一次 <AddExp>
    private ASTNode parseAddExp() {
        ASTNode node = new ASTNode(AstType.ADD_EXP);
        node.addChild(parseMulExp());
        emit(AstType.ADD_EXP);
        while (check(TokenType.PLUS) || check(TokenType.MINU)) {
            node.opTokens.add(next());      // 记录运算符：+ / -
            node.addChild(parseMulExp());
            emit(AstType.ADD_EXP);
        }
        return node;
    }

    // RelExp -> AddExp | RelExp ('<' | '>' | '<=' | '>=') AddExp
    private ASTNode parseRelExp() {
        ASTNode node = new ASTNode(AstType.REL_EXP);
        node.addChild(parseAddExp());
        emit(AstType.REL_EXP);
        while (check(TokenType.LSS) || check(TokenType.GRE) || check(TokenType.LEQ) || check(TokenType.GEQ)) {
            node.opTokens.add(next());      // 记录运算符：< > <= >=
            node.addChild(parseAddExp());
            emit(AstType.REL_EXP);
        }
        return node;
    }

    // EqExp -> RelExp | EqExp ('==' | '!=') RelExp
    private ASTNode parseEqExp() {
        ASTNode node = new ASTNode(AstType.EQ_EXP);
        node.addChild(parseRelExp());
        emit(AstType.EQ_EXP);
        while (check(TokenType.EQL) || check(TokenType.NEQ)) {
            node.opTokens.add(next());      // 记录运算符：== !=
            node.addChild(parseRelExp());
            emit(AstType.EQ_EXP);
        }
        return node;
    }

    // LAndExp -> EqExp | LAndExp '&&' EqExp   词法 a（写成单个 '&'）
    private ASTNode parseLAndExp() {
        ASTNode node = new ASTNode(AstType.L_AND_EXP);
        node.addChild(parseEqExp());
        emit(AstType.L_AND_EXP);
        while (check(TokenType.AND)) {
            node.opTokens.add(next());      // 记录 &&（节点类型本身已能区分，统一记录便于中端处理）
            node.addChild(parseEqExp());
            emit(AstType.L_AND_EXP);
        }
        return node;
    }

    // LOrExp -> LAndExp | LOrExp '||' LAndExp   词法 a（写成单个 '|'）
    private ASTNode parseLOrExp() {
        ASTNode node = new ASTNode(AstType.L_OR_EXP);
        node.addChild(parseLAndExp());
        emit(AstType.L_OR_EXP);
        while (check(TokenType.OR)) {
            node.opTokens.add(next());      // 记录 ||
            node.addChild(parseLAndExp());
            emit(AstType.L_OR_EXP);
        }
        return node;
    }

    // ConstExp -> AddExp   注：其中的 Ident 必须是常量，否则语义 e
    private ASTNode parseConstExp() {
        ASTNode node = new ASTNode(AstType.CONST_EXP);
        node.addChild(parseAddExp());
        emit(AstType.CONST_EXP);
        return node;
    }
}