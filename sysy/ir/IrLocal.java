package sysy.ir;

/**
 * 局部存储（alloca 的结果）：标量、数组、或存放数组形参指针的槽。
 *
 * <p>它本身是一个地址值，类型为 {@code PTR(allocType)}；在 LLVM 中对应
 * {@code %name = alloca <allocType>}，在 MIPS 中对应栈帧里的一块槽。
 */
public final class IrLocal extends IrValue {

    public final String name;      // 不含 '%'
    public final IrType allocType; // 被分配的类型（可以是数组，甚至是指针）
    public IrInstruction def;

    public IrLocal(String name, IrType allocType) {
        super(IrType.pointerTo(allocType));
        this.name = name;
        this.allocType = allocType;
    }

    @Override
    public String llvmOperand() { return "%" + name; }

    @Override
    public String toString() { return "%" + name; }
}
