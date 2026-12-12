package sysy.ir;

/**
 * 全局变量 / 全局数组 / static 局部变量。
 *
 * <p>allocType 是存储对象的类型（i32 / i8 / [n x T]），
 * 作为值使用时它是一个指向该对象的地址（PTR(allocType)）。
 */
public final class IrGlobal extends IrValue {

    public final String name;       // 不含 '@'
    public final IrType allocType;
    public final boolean internal;  // static 局部变量用 internal global
    public final boolean isConst;
    /** 初始化值，长度 = 元素个数；标量长度为 1。全局无初值时全 0。 */
    public final int[] init;

    public IrGlobal(String name, IrType allocType, boolean internal, boolean isConst, int[] init) {
        super(IrType.pointerTo(allocType));
        this.name = name;
        this.allocType = allocType;
        this.internal = internal;
        this.isConst = isConst;
        this.init = init;
    }

    public boolean isArray() { return allocType.isArray(); }

    public int length() { return allocType.isArray() ? allocType.length : 1; }

    @Override
    public String llvmOperand() { return "@" + name; }

    @Override
    public String toString() { return "@" + name; }
}
