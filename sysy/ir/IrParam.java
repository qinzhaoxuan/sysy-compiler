package sysy.ir;

/** 函数形参的入口值（后续会被 store 进形参的 alloca 槽）。 */
public final class IrParam extends IrValue {

    public final String name;   // 不含 '%'
    public final int index;

    public IrParam(String name, int index, IrType type) {
        super(type);
        this.name = name;
        this.index = index;
    }

    @Override
    public String llvmOperand() { return "%" + name; }

    @Override
    public String toString() { return "%" + name; }
}
