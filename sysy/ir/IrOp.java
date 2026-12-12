package sysy.ir;

/** 中间代码指令种类。 */
public enum IrOp {
    ALLOCA,     // %local = alloca T
    LOAD,       // %t = load T, addr
    STORE,      // store T v, addr
    GEP,        // %t = getelementptr ...
    BIN,        // add/sub/mul/sdiv/srem/udiv/urem
    ICMP,       // 比较，结果统一为 i32 0/1
    ZEXT,       // i8 -> i32
    TRUNC,      // i32 -> i8
    CALL,       // 用户函数或运行时库
    BR,         // 无条件跳转
    COND_BR,    // 条件跳转
    RET,        // 返回
    UNREACHABLE
}
