package sysy.semantic;

/**
 * 表达式的取值类型名（语义分析用的 5 种类型，与文法说明一致）。
 *
 * <p>注意与"符号表输出类型名"区分：后者是 symbol.txt 里的
 * {@code int / ConstInt / IntArray / StaticChar / IntFunc ...}，
 * 由 {@link sysy.semantic.Symbol#typeName()} 按声明信息拼出。
 *
 * <p><b>扩展点</b>：以后若新增基本类型（如 bool），在这里加常量，
 * 并补上 {@link sysy.semantic.Symbol#typeName()} 与语义分析里对应的分支。
 */
public final class TypeName {

    public static final String INT      = "int";
    public static final String CHAR     = "char";
    public static final String INT_ARR  = "int[]";
    public static final String CHAR_ARR = "char[]";
    public static final String VOID     = "void";

    private TypeName() {
    }

    /** 是否基本类型（int / char），即能否参与运算、传参、作为下标等。 */
    public static boolean isScalar(String type) {
        return INT.equals(type) || CHAR.equals(type);
    }

    /** 数组类型对应的元素类型；非数组返回 null。 */
    public static String elementOf(String arrayType) {
        if (INT_ARR.equals(arrayType))  return INT;
        if (CHAR_ARR.equals(arrayType)) return CHAR;
        return null;
    }
}
