package sysy.semantic;

import java.util.List;

/**
 * 符号表条目：名字 + 声明信息 + 所在作用域。
 *
 * <p>类型信息用结构化字段保存（基本类型 / const / static / 数组 / 函数），
 * 语义检查直接读字段，不需要去解析类型名字符串；
 * 符号表输出（symbol.txt）要求的类型名由 {@link #typeName()} 现拼。
 *
 * <p><b>扩展点</b>：新增基本类型、多维数组等，只需改 {@link #typeName()} 与
 * {@link #valueType()}；语义检查用的是 {@link TypeName} 里的取值类型，
 * 不受类型名拼写影响。
 */
public class Symbol {

    public final String name;        // 标识符
    public final int lineNum;        // 声明所在行
    public int scopeId;              // 作用域编号（由 SymbolTable 填写）

    public String baseType;          // 基本类型："int" / "char"；函数为 null
    public boolean isConst;          // const 修饰
    public boolean isStatic;         // static 修饰
    public boolean isArray;          // 数组（含数组形参）
    public boolean isFunc;           // 函数

    public String returnType;        // 函数返回类型："int" / "char" / "void"
    public List<String> paramTypes;  // 函数形参的取值类型：int / char / int[] / char[]

    // ---- 以下字段供中间代码生成使用（语义阶段填部分，IR 构建时补齐常量值）----
    public boolean isGlobal;         // 全局声明（含全局 const）
    public boolean isParam;          // 函数形参
    public int arrayLength = -1;     // 数组长度（元素个数），非数组为 -1
    public Integer constValue;       // 标量常量的值（int 按 32 位，char 按 0..255）
    public int[] constArray;         // 常量数组的元素值，长度 = arrayLength

    public Symbol(String name, int scopeId, int lineNum) {
        this.name = name;
        this.scopeId = scopeId;
        this.lineNum = lineNum;
    }

    /**
     * 符号表输出用的类型名：<br>
     * 变量/常量：Int、Char、IntArray、CharArray、ConstInt、StaticIntArray …<br>
     * 函数：IntFunc、CharFunc、VoidFunc
     */
    public String typeName() {
        if (isFunc) {
            if (TypeName.INT.equals(returnType)) return "IntFunc";
            if (TypeName.CHAR.equals(returnType)) return "CharFunc";
            return "VoidFunc";
        }
        boolean isInt = TypeName.INT.equals(baseType);
        if (isArray) {
            if (isConst)  return isInt ? "ConstIntArray" : "ConstCharArray";
            if (isStatic) return isInt ? "StaticIntArray" : "StaticCharArray";
            return isInt ? "IntArray" : "CharArray";
        }
        if (isConst)  return isInt ? "ConstInt" : "ConstChar";
        if (isStatic) return isInt ? "StaticInt" : "StaticChar";
        return isInt ? "Int" : "Char";
    }

    /** 语义检查用的取值类型：int / char / int[] / char[]；函数名不是值，返回 null。 */
    public String valueType() {
        if (isFunc) return null;
        return isArray ? baseType + "[]" : baseType;
    }

    /** 数组取下标后的元素类型；非数组返回 null。 */
    public String elementType() {
        return isArray ? baseType : null;
    }
}
