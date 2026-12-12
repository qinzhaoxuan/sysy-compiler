package sysy.ir;

/**
 * 字符串常量（模块级全局对象）。
 *
 * <p>{@link #bytes} 含结尾的 0，类型为 {@code [N x i8]}；作为值使用时是
 * 指向该数组的地址。传给 put_string / 作为 char[] 时需要先 GEP 到首元素。
 */
public final class IrString extends IrValue {

    public final String label;   // 不含 '@'，如 .str0
    public final byte[] bytes;   // 含结尾 0

    public IrString(String label, byte[] bytes) {
        super(IrType.pointerTo(IrType.arrayOf(bytes.length, IrType.I8)));
        this.label = label;
        this.bytes = bytes;
    }

    @Override
    public String llvmOperand() { return "@" + label; }

    @Override
    public String toString() { return "@" + label; }
}
