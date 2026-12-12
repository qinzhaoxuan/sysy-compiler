package sysy.parser;

import sysy.lexer.Token;
import sysy.semantic.Symbol;

import java.util.ArrayList;
import java.util.List;

/**
 * 语法树节点。
 *
 * <p>字段说明（只填与本节点相关的）：
 * <ul>
 *   <li>{@link #nodeType}  —— 节点类型，取值见 {@link AstType}</li>
 *   <li>{@link #kind}      —— 同名节点的"形态"：语句种类、case/default、初值形态
 *                              （常量见 {@link AstType.StmtKind} / {@link AstType.CaseKind}
 *                              / {@link AstType.InitKind}）</li>
 *   <li>{@link #declType}  —— 声明类型或函数返回类型："int" / "char" / "void"</li>
 *   <li>{@link #name}      —— 标识符名字（声明处、LVal、函数调用处）</li>
 *   <li>{@link #token}     —— 定位用 token：报错行号、字面量取值都取自它</li>
 *   <li>{@link #formatStr} —— printf 的格式串（含引号）</li>
 *   <li>{@link #endLine}   —— Block 结尾 '}' 的行号，供 g 类错误定位</li>
 *   <li>{@link #children}  —— 子节点，按文法产生式右部的顺序存放</li>
 * </ul>
 */
public class ASTNode {

    public String nodeType;

    /** 形态标记，含义随节点类型而定，见类注释。 */
    public String kind;

    /** 声明/返回类型：BType、FuncType、FuncDef、FuncFParam、FuncDecl 节点使用。 */
    public String declType;

    public String name;
    public Token token;
    public String formatStr;
    public int endLine = -1;

    public boolean isConst;      // const 修饰（ConstDecl / ConstDef）
    public boolean isStatic;     // static 修饰（VarDecl）
    public boolean isArray;      // 数组：ConstDef / VarDef / FuncFParam

    /**
     * 二元/逻辑表达式各相邻操作数之间的运算符，长度 = children.size() - 1。
     * 例：{@code a + b - c} 的 AddExp 节点 children = [a, b, c]，opTokens = [+, -]。
     */
    public List<Token> opTokens = new ArrayList<>();

    /**
     * 语义分析解析出的符号（LVal / 函数调用 / 声明 / 形参节点）。
     * 中间代码生成直接用它取类型、常量值、存储类别，不再重建作用域。
     */
    public Symbol symbol;

    public List<ASTNode> children = new ArrayList<>();

    public ASTNode(String nodeType) {
        this.nodeType = nodeType;
    }

    public void addChild(ASTNode child) {
        if (child != null) this.children.add(child);
    }
}
