package sysy.lexer;

import sysy.common.Diagnostics;
import sysy.common.ErrorCode;

import java.util.ArrayList;
import java.util.List;

/**
 * 词法分析器：把源程序切分成记号（{@link Token}）序列。
 *
 * <p>只报一种错误：a（非法符号）。除 {@code &} / {@code |} 外，本语言的字符集都是合法的，
 * 因此实际会触发的只有：
 * <ul>
 *   <li>单独的 {@code &} 或 {@code |} —— 按文法要求仍当作 {@code &&} / {@code ||} 生成记号，
 *       同时报 a（单词本身仍记 {@code &} / {@code |}）；</li>
 *   <li>字符串 / 字符常量、块注释未闭合（异常输入，非评测用例）。</li>
 * </ul>
 *
 * <p><b>扩展点</b>：新增关键字改 {@link KeywordTable}，新增运算符改 {@link OperatorTable}，
 * 本类只在需要新的扫描形态（如十六进制常量）时才需要改动。
 */
public class Lexer {

    private final String source;
    private final Diagnostics diagnostics;
    private final int length;
    private int pos;
    private int lineNum;

    /**
     * 词法分析输出缓冲：每个记号一行，格式为 {@code 类别码 原文}，
     * 中间用一个空格分隔（例如 {@code INTTK int}、{@code IDENFR a}、{@code SEMICN ;}）。
     * 与 {@code Parser.output} 类似，但这里只记录 token，不记录非终结符。
     */
    private final List<String> output = new ArrayList<>();

    public Lexer(String source, Diagnostics diagnostics) {
        this.source = source;
        this.diagnostics = diagnostics;
        this.pos = 0;
        this.lineNum = 1;
        this.length = source.length();
    }

    /** 返回 {@link #tokenize()} 产出的“类别码 原文”列表（按扫描顺序）。 */
    public List<String> getOutput() {
        return output;
    }

    /**
     * 扫描整个源程序，返回记号序列；错误报给构造函数传入的 {@link Diagnostics}。
     * 同时把每个记号的“类别码 原文”写入 {@link #output}。
     */
    public List<Token> tokenize() {
        List<Token> tokens = new ArrayList<>();
        output.clear();
        while (pos < length) {
            char c = source.charAt(pos);

            if (c == ' ' || c == '\t' || c == '\r') {          // 空白
                pos++;
                continue;
            }
            if (c == '\n') {
                lineNum++;
                pos++;
                continue;
            }
            if (c == '/' && skipComment()) {                   // 注释
                continue;
            }
            if (isLetter(c)) {                                 // 标识符与关键字
                addToken(tokens, readWord());
                continue;
            }
            if (isDigit(c)) {                                  // 整型常量
                addToken(tokens, readNumber());
                continue;
            }
            if (c == '"') {                                    // 字符串常量
                Token t = readQuoted(TokenType.STRCON);
                if (t != null) addToken(tokens, t);
                continue;
            }
            if (c == '\'') {                                   // 字符常量
                Token t = readQuoted(TokenType.CHARCON);
                if (t != null) addToken(tokens, t);
                continue;
            }
            Token op = readOperator();                         // 运算符与界符
            if (op != null) {
                addToken(tokens, op);
                continue;
            }

            diagnostics.addLexer(lineNum, ErrorCode.ILLEGAL_SYMBOL);   // 其它非法字符
            pos++;
        }
        return tokens;
    }

    // ==================== 扫描细节 ====================

    /** 把 token 同时加入返回序列和输出缓冲，避免漏记任何产生路径。 */
    private void addToken(List<Token> tokens, Token token) {
        tokens.add(token);
        output.add(token.getType() + " " + token.getValue());
    }

    private boolean isLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * 已停在 '/' 上：若是注释则跳过并返回 true，否则返回 false（交由运算符表处理）。
     * 块注释跨行时同步行号。
     */
    private boolean skipComment() {
        if (pos + 1 >= length) return false;
        char next = source.charAt(pos + 1);
        if (next == '/') {                                     // 单行注释：到换行前
            pos += 2;
            while (pos < length && source.charAt(pos) != '\n') {
                pos++;
            }
            return true;
        }
        if (next == '*') {                                     // 块注释：到最近的 */
            pos += 2;
            boolean closed = false;
            while (pos + 1 < length) {
                if (source.charAt(pos) == '*' && source.charAt(pos + 1) == '/') {
                    pos += 2;
                    closed = true;
                    break;
                }
                if (source.charAt(pos) == '\n') {
                    lineNum++;
                }
                pos++;
            }
            if (!closed) {                                     // 注释未闭合（异常输入）
                diagnostics.addLexer(lineNum, ErrorCode.ILLEGAL_SYMBOL);
            }
            return true;
        }
        return false;
    }

    private Token readWord() {
        int start = pos;
        while (pos < length && (isLetter(source.charAt(pos)) || isDigit(source.charAt(pos)))) {
            pos++;
        }
        String word = source.substring(start, pos);
        String type = KeywordTable.KEYWORDS.getOrDefault(word, TokenType.IDENFR);
        return new Token(type, word, lineNum);
    }

    private Token readNumber() {
        int start = pos;
        while (pos < length && isDigit(source.charAt(pos))) {
            pos++;
        }
        return new Token(TokenType.INTCON, source.substring(start, pos), lineNum);
    }

    /**
     * 扫描字符串（"..."）或字符（'...'）常量。返回 null 表示未闭合（已报 a）。
     * 反斜杠后一个字符整体跳过，因此 {@code \n}、{@code \'} 等转义不会被误判为结束。
     */
    private Token readQuoted(String tokenType) {
        int start = pos;
        pos++;
        boolean closed = false;
        while (pos < length) {
            char cur = source.charAt(pos);
            if (cur == (tokenType.equals(TokenType.STRCON) ? '"' : '\'')) {
                closed = true;
                pos++;
                break;
            }
            if (cur == '\n') {
                break;                                          // 换行说明没闭合
            }
            if (cur == '\\' && pos + 1 < length) {
                pos += 2;                                       // 跳过转义符
            } else {
                pos++;
            }
        }
        if (!closed) {
            diagnostics.addLexer(lineNum, ErrorCode.ILLEGAL_SYMBOL);
            return null;
        }
        return new Token(tokenType, source.substring(start, pos), lineNum);
    }

    /**
     * 运算符与界符：先双字符（{@code <=} 优先于 {@code <}），再单字符，
     * 最后是只写一半的 {@code &} / {@code |}（报 a，但仍生成 && / || 记号）。
     */
    private Token readOperator() {
        if (pos + 1 < length) {
            String two = source.substring(pos, pos + 2);
            String type = OperatorTable.TWO_CHAR.get(two);
            if (type != null) {
                pos += 2;
                return new Token(type, two, lineNum);
            }
        }
        char c = source.charAt(pos);
        String pairType = OperatorTable.SINGLE_OF_PAIR.get(c);
        if (pairType != null) {
            diagnostics.addLexer(lineNum, ErrorCode.ILLEGAL_SYMBOL);
            pos++;
            return new Token(pairType, String.valueOf(c), lineNum);
        }
        String type = OperatorTable.ONE_CHAR.get(c);
        if (type != null) {
            pos++;
            return new Token(type, String.valueOf(c), lineNum);
        }
        return null;
    }
}
