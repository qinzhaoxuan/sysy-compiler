package sysy.ir;

import sysy.lexer.Token;
import sysy.lexer.TokenType;
import sysy.parser.ASTNode;
import sysy.parser.AstType;
import sysy.semantic.Symbol;
import sysy.semantic.TypeName;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * 常量表达式求值器（中端准备）。
 *
 * <p>只处理语义阶段已确认为编译期常量的表达式：数字、字符常量、常量标识符、
 * 常量数组元素、显式类型转换、一元 {@code + - !}、二元算术/关系/逻辑。
 * 不是常量（变量、函数调用、非常量下标等）返回 null。
 *
 * <p>char 按 8 位无符号处理：算术结果模 256；除法/取余按无符号；比较也按无符号。
 * int 按 32 位有符号处理（Java int 的 / % 与 C99 向零截断一致）。
 */
public final class ConstEvaluator {

    /** 求值结果：类型（int/char）+ 值。 */
    public static final class ConstVal {
        public final String type;
        public final int value;

        public ConstVal(String type, int value) {
            this.type = type;
            this.value = TypeName.CHAR.equals(type) ? (value & 0xff) : value;
        }
    }

    private ConstEvaluator() {
    }

    /** 求值；不是编译期常量时返回 null。 */
    public static ConstVal eval(ASTNode n) {
        if (n == null) return null;
        switch (n.nodeType) {
            case AstType.EXP:
            case AstType.CONST_EXP:
            case AstType.COND:
            case AstType.PRIMARY_EXP:
                return n.children.isEmpty() ? null : eval(n.children.get(0));
            case AstType.NUMBER: {
                if (n.token == null) return null;
                if (TokenType.CHARCON.equals(n.token.getType())) {
                    return new ConstVal(TypeName.CHAR, charValue(n.token.getValue()));
                }
                return new ConstVal(TypeName.INT, intValue(n.token.getValue()));
            }
            case AstType.L_VAL:
                return evalLVal(n);
            case AstType.UNARY_EXP:
                return evalUnary(n);
            case AstType.MUL_EXP:
            case AstType.ADD_EXP:
                return evalArith(n);
            case AstType.REL_EXP:
                return evalCompare(n, false);
            case AstType.EQ_EXP:
                return evalCompare(n, true);
            case AstType.L_AND_EXP:
                return evalLogical(n, true);
            case AstType.L_OR_EXP:
                return evalLogical(n, false);
            default:
                return null;
        }
    }

    /** 求一个必须是 int 类型的常量表达式（数组长度、下标等）；失败返回 null。 */
    public static Integer evalInt(ASTNode n) {
        ConstVal v = eval(n);
        if (v == null || !TypeName.INT.equals(v.type)) return null;
        return v.value;
    }

    private static ConstVal evalLVal(ASTNode n) {
        Symbol s = n.symbol;
        if (s == null || !s.isConst || s.isFunc) return null;
        if (n.children.isEmpty()) {
            if (s.isArray || s.constValue == null) return null;
            return new ConstVal(s.baseType, s.constValue);
        }
        if (!s.isArray || s.constArray == null) return null;
        Integer idx = evalInt(n.children.get(0));
        if (idx == null || idx < 0 || idx >= s.constArray.length) return null;
        return new ConstVal(s.baseType, s.constArray[idx]);
    }

    private static ConstVal evalUnary(ASTNode n) {
        if (n.name != null || n.children.isEmpty()) return null;   // 函数调用不是常量
        ASTNode first = n.children.get(0);
        if (AstType.UNARY_OP.equals(first.nodeType)) {
            if (n.children.size() < 2) return null;
            ConstVal v = eval(n.children.get(1));
            if (v == null || first.token == null) return null;
            String op = first.token.getType();
            if (TokenType.NOT.equals(op)) return new ConstVal(TypeName.INT, v.value == 0 ? 1 : 0);
            if (TokenType.PLUS.equals(op)) return v;
            if (TokenType.MINU.equals(op)) {
                return new ConstVal(v.type, TypeName.CHAR.equals(v.type) ? (-v.value) & 0xff : -v.value);
            }
            return null;
        }
        if (AstType.B_TYPE.equals(first.nodeType)) {
            if (n.children.size() < 2 || first.declType == null) return null;
            ConstVal v = eval(n.children.get(1));
            if (v == null) return null;
            if (TypeName.CHAR.equals(first.declType)) return new ConstVal(TypeName.CHAR, v.value & 0xff);
            return new ConstVal(TypeName.INT, v.value);
        }
        return eval(first);
    }

    private static ConstVal evalArith(ASTNode n) {
        if (n.children.isEmpty() || n.opTokens.size() != n.children.size() - 1) return null;
        ConstVal acc = eval(n.children.get(0));
        if (acc == null) return null;
        for (int i = 1; i < n.children.size(); i++) {
            ConstVal rhs = eval(n.children.get(i));
            if (rhs == null || !acc.type.equals(rhs.type)) return null;
            Token opTok = n.opTokens.get(i - 1);
            if (opTok == null) return null;
            String op = opTok.getType();
            boolean isChar = TypeName.CHAR.equals(acc.type);
            int x = isChar ? (acc.value & 0xff) : acc.value;
            int y = isChar ? (rhs.value & 0xff) : rhs.value;
            int r;
            if (TokenType.PLUS.equals(op)) {
                r = x + y;
            } else if (TokenType.MINU.equals(op)) {
                r = x - y;
            } else if (TokenType.MULT.equals(op)) {
                r = x * y;
            } else if (TokenType.DIV.equals(op)) {
                if (y == 0) return null;
                r = isChar ? ((x & 0xff) / (y & 0xff)) : (x / y);
            } else if (TokenType.MOD.equals(op)) {
                if (y == 0) return null;
                r = isChar ? ((x & 0xff) % (y & 0xff)) : (x % y);
            } else {
                return null;
            }
            acc = new ConstVal(acc.type, isChar ? (r & 0xff) : r);
        }
        return acc;
    }

    private static ConstVal evalCompare(ASTNode n, boolean equality) {
        if (n.children.isEmpty() || n.opTokens.size() != n.children.size() - 1) return null;
        ConstVal acc = eval(n.children.get(0));
        if (acc == null) return null;
        for (int i = 1; i < n.children.size(); i++) {
            ConstVal rhs = eval(n.children.get(i));
            if (rhs == null || !acc.type.equals(rhs.type)) return null;
            Token opTok = n.opTokens.get(i - 1);
            if (opTok == null) return null;
            String op = opTok.getType();
            boolean isChar = TypeName.CHAR.equals(acc.type);
            int x = isChar ? (acc.value & 0xff) : acc.value;
            int y = isChar ? (rhs.value & 0xff) : rhs.value;
            boolean r;
            if (equality) {
                if (TokenType.EQL.equals(op)) r = (x == y);
                else if (TokenType.NEQ.equals(op)) r = (x != y);
                else return null;
            } else {
                if (TokenType.LSS.equals(op)) r = x < y;
                else if (TokenType.GRE.equals(op)) r = x > y;
                else if (TokenType.LEQ.equals(op)) r = x <= y;
                else if (TokenType.GEQ.equals(op)) r = x >= y;
                else return null;
            }
            acc = new ConstVal(TypeName.INT, r ? 1 : 0);
        }
        return acc;
    }

    private static ConstVal evalLogical(ASTNode n, boolean and) {
        if (n.children.isEmpty()) return null;
        ConstVal acc = eval(n.children.get(0));
        if (acc == null) return null;
        for (int i = 1; i < n.children.size(); i++) {
            boolean leftTrue = acc.value != 0;
            if (and && !leftTrue) { acc = new ConstVal(TypeName.INT, 0); continue; }
            if (!and && leftTrue) { acc = new ConstVal(TypeName.INT, 1); continue; }
            ConstVal rhs = eval(n.children.get(i));
            if (rhs == null) return null;
            acc = new ConstVal(TypeName.INT, rhs.value != 0 ? 1 : 0);
        }
        return new ConstVal(TypeName.INT, acc.value != 0 ? 1 : 0);
    }

    // ==================== 字面量 ====================

    public static int charValue(String lit) {
        if (lit == null || lit.length() < 3) return 0;
        char c = lit.charAt(1);
        if (c != '\\' || lit.length() < 4) return c;
        char e = lit.charAt(2);
        switch (e) {
            case 'n': return '\n';
            case 't': return '\t';
            case 'r': return '\r';
            case '0': return 0;
            case '\\': return '\\';
            case '\'': return '\'';
            default: return e;
        }
    }

    public static int intValue(String lit) {
        try {
            return Integer.parseInt(lit);
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * 解码 StringConst（含首尾引号）为字节序列（不含结尾 0）。
     * 文法只保证 \n，这里同时兼容常见转义。
     */
    public static byte[] decodeString(String literalWithQuotes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (literalWithQuotes == null || literalWithQuotes.length() < 2) return out.toByteArray();
        int end = literalWithQuotes.length() - 1;
        for (int i = 1; i < end; i++) {
            char c = literalWithQuotes.charAt(i);
            if (c != '\\' || i + 1 >= end) {
                out.write(c & 0xff);
                continue;
            }
            char e = literalWithQuotes.charAt(++i);
            switch (e) {
                case 'n': out.write('\n'); break;
                case 't': out.write('\t'); break;
                case 'r': out.write('\r'); break;
                case '0': out.write(0); break;
                case '\\': out.write('\\'); break;
                case '\'': out.write('\''); break;
                case '"': out.write('"'); break;
                default: out.write(e & 0xff); break;
            }
        }
        return out.toByteArray();
    }
}
