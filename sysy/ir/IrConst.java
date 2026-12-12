package sysy.ir;

/** 整型/字符常量。char 的值始终归一化到 0..255。 */
public final class IrConst extends IrValue {

    public final int value;

    public IrConst(int value, IrType type) {
        super(type);
        this.value = (type == IrType.I8) ? (value & 0xff) : value;
    }

    public static IrConst i32(int value) { return new IrConst(value, IrType.I32); }
    public static IrConst i8(int value)  { return new IrConst(value, IrType.I8); }
    public static IrConst zero(IrType t) { return new IrConst(0, t); }

    @Override
    public String llvmOperand() {
        return String.valueOf(value);
    }

    @Override
    public String toString() { return llvmOperand(); }
}
