package sysy.lexer;

import java.util.HashMap;
import java.util.Map;

/**
 * 关键字表：标识符扫描出来后在这里查表，命中即是关键字，否则是普通标识符（IDENFR）。
 *
 * <p><b>扩展点</b>：新增关键字只需在这里加一行
 * {@code KEYWORDS.put("新词", TokenType.新词常量);}，词法器不用改。
 * 注意关键字是保留字，测试程序不会把它们当标识符用。
 */
public class KeywordTable {

    public static final Map<String, String> KEYWORDS = new HashMap<>();

    static {
        KEYWORDS.put("main", TokenType.MAINTK);
        KEYWORDS.put("const", TokenType.CONSTTK);
        KEYWORDS.put("int", TokenType.INTTK);
        KEYWORDS.put("char", TokenType.CHARTK);
        KEYWORDS.put("void", TokenType.VOIDTK);
        KEYWORDS.put("if", TokenType.IFTK);
        KEYWORDS.put("else", TokenType.ELSETK);
        KEYWORDS.put("while", TokenType.WHILETK);
        KEYWORDS.put("break", TokenType.BREAKTK);
        KEYWORDS.put("continue", TokenType.CONTINUETK);
        KEYWORDS.put("return", TokenType.RETURNTK);
        KEYWORDS.put("printf", TokenType.PRINTFTK);
        KEYWORDS.put("switch", TokenType.SWITCHTK);
        KEYWORDS.put("case", TokenType.CASETK);
        KEYWORDS.put("default", TokenType.DEFAULTTK);
        KEYWORDS.put("static", TokenType.STATICTK);
    }

    private KeywordTable() {
    }
}
