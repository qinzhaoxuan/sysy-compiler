package sysy.common;

/**
 * 错误类别码（对应文法说明"六、错误处理"里的 a ~ n）。
 *
 * <p>三类错误来源：
 * <ul>
 *   <li>a        —— 词法分析（{@code sysy.lexer}）</li>
 *   <li>i/j/k    —— 语法分析（{@code sysy.parser}）</li>
 *   <li>其余      —— 语义分析（{@code sysy.semantic}）</li>
 * </ul>
 *
 * <p><b>扩展点</b>：以后要新增一类错误时，在这里加一个枚举常量，
 * 然后在产生该错误的地方用 {@code ErrorCode.XXX} 收集即可（输出格式自动带上字母码）。
 */
public enum ErrorCode {

    /** a 非法符号：出现了 {@code &} 或 {@code |}（应写成 {@code &&} / {@code ||}）。报错行号为符号所在行。 */
    ILLEGAL_SYMBOL("a"),

    /** b 名字重定义：同一作用域内重复定义（变量、常量、函数、形参）。报错行号为 Ident 所在行。 */
    DUPLICATE_NAME("b"),

    /** c 未定义的名字：使用了未定义的标识符。报错行号为 Ident 所在行。 */
    UNDEFINED_NAME("c"),

    /** d 函数参数个数不匹配。报错行号为函数名所在行。 */
    PARAM_COUNT("d"),

    /** e 类型不匹配：混合运算、赋值、传参、返回值、函数/变量误用、switch-case 类型、printf 格式符等。 */
    TYPE_MISMATCH("e"),

    /** f 无返回值（void）的函数里出现了带值的 return。报错行号为 return 所在行。 */
    RETURN_MISMATCH("f"),

    /** g 有返回值的函数缺少 return 语句。报错行号为函数结尾的 {@code }} 所在行。 */
    MISSING_RETURN("g"),

    /** h 不能改变常量的值：对常量（含常量数组元素）赋值。报错行号为 LVal 所在行。 */
    CONST_ASSIGN("h"),

    /** i 缺少分号。报错行号为分号前一个终结符所在行。 */
    MISSING_SEMICN("i"),

    /** j 缺少右小括号 {@code )}。报错行号为右小括号前一个终结符所在行。 */
    MISSING_RPARENT("j"),

    /** k 缺少右中括号 {@code ]}。报错行号为右中括号前一个终结符所在行。 */
    MISSING_RBRACK("k"),

    /** l printf 中格式字符与表达式个数不匹配。报错行号为 printf 所在行。 */
    PRINTF_COUNT("l"),

    /** m 在非循环块中使用 break / continue。报错行号为 break / continue 所在行。 */
    BAD_BREAK_CONTINUE("m"),

    /** n switch 语句中 case 常量重复，或出现多个 default。报错行号为重复的 case / default 所在行。 */
    SWITCH_DUP_CASE("n");

    private final String code;

    ErrorCode(String code) {
        this.code = code;
    }

    /** 输出到 error.txt 的类别码，如 "c"。 */
    public String code() {
        return code;
    }
}
