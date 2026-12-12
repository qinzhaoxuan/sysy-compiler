package sysy.lexer;

/**
 * 记号类型常量（终结符）。解析器里的 {@code check(...)} / {@code expect(...)} 只认这里的常量。
 *
 * <p><b>扩展点</b>：新增终结符时在这里加一个常量，再在 {@link KeywordTable}
 * （关键字）或 {@link OperatorTable}（运算符/界符）里登记它的识别方式。
 */
public final class TokenType {

    // 标识符、常量
    public static final String IDENFR = "IDENFR";
    public static final String INTCON = "INTCON";
    public static final String CHARCON = "CHARCON";
    public static final String STRCON = "STRCON";

    // 关键字
    public static final String MAINTK = "MAINTK";
    public static final String CONSTTK = "CONSTTK";
    public static final String INTTK = "INTTK";
    public static final String CHARTK = "CHARTK";
    public static final String VOIDTK = "VOIDTK";
    public static final String IFTK = "IFTK";
    public static final String ELSETK = "ELSETK";
    public static final String WHILETK = "WHILETK";
    public static final String BREAKTK = "BREAKTK";
    public static final String CONTINUETK = "CONTINUETK";
    public static final String RETURNTK = "RETURNTK";
    public static final String PRINTFTK = "PRINTFTK";
    public static final String SWITCHTK = "SWITCHTK";
    public static final String CASETK = "CASETK";
    public static final String DEFAULTTK = "DEFAULTTK";
    public static final String STATICTK = "STATICTK";

    // 运算符与界符
    public static final String PLUS = "PLUS";
    public static final String MINU = "MINU";
    public static final String MULT = "MULT";
    public static final String DIV = "DIV";
    public static final String MOD = "MOD";
    public static final String LSS = "LSS";
    public static final String LEQ = "LEQ";
    public static final String GRE = "GRE";
    public static final String GEQ = "GEQ";
    public static final String EQL = "EQL";
    public static final String NEQ = "NEQ";
    public static final String ASSIGN = "ASSIGN";
    public static final String SEMICN = "SEMICN";
    public static final String COMMA = "COMMA";
    public static final String LPARENT = "LPARENT";
    public static final String RPARENT = "RPARENT";
    public static final String LBRACK = "LBRACK";
    public static final String RBRACK = "RBRACK";
    public static final String LBRACE = "LBRACE";
    public static final String RBRACE = "RBRACE";
    public static final String COLON = "COLON";
    public static final String AND = "AND";
    public static final String OR = "OR";
    public static final String NOT = "NOT";

    private TokenType() {
    }
}
