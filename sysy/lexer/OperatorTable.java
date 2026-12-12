package sysy.lexer;

import java.util.HashMap;
import java.util.Map;

/**
 * 运算符与界符表。
 *
 * <p><b>扩展点</b>：新增运算符时在这里登记一行即可（词法器自动按表扫描），
 * 例如以后要支持 {@code +=}：在 {@link #TWO_CHAR} 里加 {@code "+=" -> ASSIGN_PLUS}，
 * 并在 {@link TokenType} 里加对应常量。
 *
 * <p>匹配顺序由 {@link sysy.lexer.Lexer} 控制：先查双字符表（{@code <=} 优先于 {@code <}），
 * 再查单字符表，最后处理需要报 a 类错误的 {@link #SINGLE_OF_PAIR}。
 */
public final class OperatorTable {

    /** 双字符运算符：先于单字符匹配。 */
    public static final Map<String, String> TWO_CHAR = new HashMap<>();

    /** 单字符运算符与界符。 */
    public static final Map<Character, String> ONE_CHAR = new HashMap<>();

    /**
     * 只写了一个符号、但按"成对符号"处理的单字符：
     * 文法说明里 a 类错误要求把它们当作 {@code &&} / {@code ||} 继续解析，
     * 同时记录 a 类错误（单词本身仍按 {@code &} / {@code |} 记录）。
     */
    public static final Map<Character, String> SINGLE_OF_PAIR = new HashMap<>();

    static {
        TWO_CHAR.put("<=", TokenType.LEQ);
        TWO_CHAR.put(">=", TokenType.GEQ);
        TWO_CHAR.put("==", TokenType.EQL);
        TWO_CHAR.put("!=", TokenType.NEQ);
        TWO_CHAR.put("&&", TokenType.AND);
        TWO_CHAR.put("||", TokenType.OR);

        ONE_CHAR.put('+', TokenType.PLUS);
        ONE_CHAR.put('-', TokenType.MINU);
        ONE_CHAR.put('*', TokenType.MULT);
        ONE_CHAR.put('/', TokenType.DIV);
        ONE_CHAR.put('%', TokenType.MOD);
        ONE_CHAR.put('<', TokenType.LSS);
        ONE_CHAR.put('>', TokenType.GRE);
        ONE_CHAR.put('=', TokenType.ASSIGN);
        ONE_CHAR.put('!', TokenType.NOT);
        ONE_CHAR.put(';', TokenType.SEMICN);
        ONE_CHAR.put(',', TokenType.COMMA);
        ONE_CHAR.put('(', TokenType.LPARENT);
        ONE_CHAR.put(')', TokenType.RPARENT);
        ONE_CHAR.put('[', TokenType.LBRACK);
        ONE_CHAR.put(']', TokenType.RBRACK);
        ONE_CHAR.put('{', TokenType.LBRACE);
        ONE_CHAR.put('}', TokenType.RBRACE);
        ONE_CHAR.put(':', TokenType.COLON);

        SINGLE_OF_PAIR.put('&', TokenType.AND);
        SINGLE_OF_PAIR.put('|', TokenType.OR);
    }

    private OperatorTable() {
    }
}
