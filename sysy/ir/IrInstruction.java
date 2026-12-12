package sysy.ir;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一条中间代码指令。为控制文件数量采用"通用指令 + 字段"的形式，
 * 各 op 实际使用的字段见下方注释与静态构造方法。
 */
public final class IrInstruction {

    public final IrOp op;
    public IrBasicBlock parent;

    /** 产生的结果（ALLOCA 为 IrLocal，其余值指令为 IrTemp；STORE/BR 等为 null）。 */
    public IrValue result;
    /** 结果类型（LOAD 的加载类型、RET 的返回类型也放这里）。 */
    public IrType type;

    public IrValue a;   // 二元左操作数 / load 地址 / store 值 / br 条件 / ret 值
    public IrValue b;   // 二元右操作数 / store 地址 / gep 下标
    public String pred; // BIN 运算符（add/sub/...）或 ICMP 谓词（eq/slt/...）

    public IrType allocType;           // ALLOCA 分配的类型
    public IrFunction callee;          // CALL 用户函数
    public String runtime;             // CALL 运行时库函数名（callee 为 null 时）
    public List<IrValue> args;         // CALL 实参

    public IrBasicBlock target;        // BR
    public IrBasicBlock targetTrue;    // COND_BR
    public IrBasicBlock targetFalse;   // COND_BR

    public int line;                   // 源码行号（调试用）

    private IrInstruction(IrOp op) {
        this.op = op;
    }

    // ==================== 构造 ====================

    public static IrInstruction alloca(IrLocal local) {
        IrInstruction i = new IrInstruction(IrOp.ALLOCA);
        i.result = local;
        i.allocType = local.allocType;
        local.def = i;
        return i;
    }

    public static IrInstruction load(IrTemp result, IrValue addr, IrType loadedType) {
        IrInstruction i = new IrInstruction(IrOp.LOAD);
        i.result = result;
        i.a = addr;
        i.type = loadedType;
        result.def = i;
        return i;
    }

    public static IrInstruction store(IrValue value, IrValue addr, IrType valueType) {
        IrInstruction i = new IrInstruction(IrOp.STORE);
        i.a = value;
        i.b = addr;
        i.type = valueType;
        return i;
    }

    public static IrInstruction gep(IrTemp result, IrValue base, IrValue index) {
        IrInstruction i = new IrInstruction(IrOp.GEP);
        i.result = result;
        i.a = base;
        i.b = index;
        i.type = result.type;
        result.def = i;
        return i;
    }

    public static IrInstruction bin(String opName, IrTemp result, IrValue left, IrValue right) {
        IrInstruction i = new IrInstruction(IrOp.BIN);
        i.result = result;
        i.a = left;
        i.b = right;
        i.pred = opName;
        i.type = result.type;
        result.def = i;
        return i;
    }

    public static IrInstruction icmp(String predicate, IrTemp result, IrValue left, IrValue right) {
        IrInstruction i = new IrInstruction(IrOp.ICMP);
        i.result = result;
        i.a = left;
        i.b = right;
        i.pred = predicate;
        i.type = IrType.I32;
        result.def = i;
        return i;
    }

    public static IrInstruction cast(IrOp op, IrTemp result, IrValue value) {
        IrInstruction i = new IrInstruction(op);
        i.result = result;
        i.a = value;
        i.type = result.type;
        result.def = i;
        return i;
    }

    public static IrInstruction call(IrTemp result, IrFunction callee, String runtime,
                                     List<IrValue> args, IrType retType) {
        IrInstruction i = new IrInstruction(IrOp.CALL);
        i.result = result;
        i.callee = callee;
        i.runtime = runtime;
        i.args = new ArrayList<>(args);
        i.type = retType;
        if (result != null) result.def = i;
        return i;
    }

    public static IrInstruction call(IrTemp result, IrFunction callee, String runtime, IrValue arg, IrType retType) {
        return call(result, callee, runtime, Collections.singletonList(arg), retType);
    }

    public static IrInstruction br(IrBasicBlock target) {
        IrInstruction i = new IrInstruction(IrOp.BR);
        i.target = target;
        return i;
    }

    public static IrInstruction condBr(IrValue cond, IrBasicBlock t, IrBasicBlock f) {
        IrInstruction i = new IrInstruction(IrOp.COND_BR);
        i.a = cond;
        i.targetTrue = t;
        i.targetFalse = f;
        return i;
    }

    public static IrInstruction ret(IrValue value, IrType retType) {
        IrInstruction i = new IrInstruction(IrOp.RET);
        i.a = value;
        i.type = retType;
        return i;
    }

    public static IrInstruction unreachable() {
        return new IrInstruction(IrOp.UNREACHABLE);
    }

    // ==================== 辅助 ====================

    public boolean isTerminator() {
        return op == IrOp.BR || op == IrOp.COND_BR || op == IrOp.RET || op == IrOp.UNREACHABLE;
    }

    /** 把本指令中所有直接引用某个值的地方替换为新值（常量折叠用）。 */
    public void replaceOperand(IrValue oldValue, IrValue newValue) {
        if (a == oldValue) a = newValue;
        if (b == oldValue) b = newValue;
        if (args != null) {
            for (int k = 0; k < args.size(); k++) {
                if (args.get(k) == oldValue) args.set(k, newValue);
            }
        }
    }

    @Override
    public String toString() {
        return op + (result != null ? " " + result : "") + (pred != null ? " " + pred : "");
    }
}
