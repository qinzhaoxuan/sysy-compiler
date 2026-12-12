package sysy.ir;

/** 中间代码中的一个值：常量、临时值、局部存储、全局存储、字符串、形参。 */
public abstract class IrValue {

    public final IrType type;

    protected IrValue(IrType type) {
        this.type = type;
    }

    /** LLVM 文本中的写法（局部名/全局名/字面量）。 */
    public abstract String llvmOperand();
}
