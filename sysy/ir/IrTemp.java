package sysy.ir;

/** 指令产生的新临时值（每函数内编号唯一）。 */
public final class IrTemp extends IrValue {

    public final int id;
    public IrInstruction def;

    public IrTemp(int id, IrType type) {
        super(type);
        this.id = id;
    }

    public String name() { return "%t" + id; }

    @Override
    public String llvmOperand() { return name(); }

    @Override
    public String toString() { return name(); }
}
