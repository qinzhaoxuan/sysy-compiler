package sysy.lexer;

/**
 * 一个记号：类型（{@link TokenType}）、原文（{@code &}、{@code 123}、{@code 'a'} …）和所在行号。
 *
 * <p>行号用于报错定位：词法/语法/语义三个阶段的行号都取自这里。
 */
public class Token {

    private final String type;
    private final String value;
    private final int lineNum;

    public Token(String type, String value, int lineNum) {
        this.type = type;
        this.value = value;
        this.lineNum = lineNum;
    }

    public String getType() {
        return type;
    }

    public String getValue() {
        return value;
    }

    public int getLineNum() {
        return lineNum;
    }
}
