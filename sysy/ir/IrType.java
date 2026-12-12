package sysy.ir;

import java.util.Objects;

/**
 * 中间代码的类型。
 *
 * <p>只保留 SysY 需要的五种：i32 / i8 / 指针 / 定长数组 / void。
 * 指针显式保留元素类型，便于 GEP、load/store 做类型检查；
 * 输出 LLVM IR 时按评测机要求使用<b>类型化指针</b>（{@code i32*}、{@code i8*}），
 * 而不是新版 LLVM 的 opaque {@code ptr}。
 *
 * <p>类型是值对象：结构相同的类型 equals 相等，可直接用于 Map 查找。
 */
public final class IrType {

    public enum Kind { I32, I8, PTR, ARRAY, VOID }

    public final Kind kind;
    /** PTR 的元素类型 / ARRAY 的元素类型；其它为 null。 */
    public final IrType elem;
    /** ARRAY 的长度；其它为 0。 */
    public final int length;

    public static final IrType I32  = new IrType(Kind.I32, null, 0);
    public static final IrType I8   = new IrType(Kind.I8, null, 0);
    public static final IrType VOID = new IrType(Kind.VOID, null, 0);

    private IrType(Kind kind, IrType elem, int length) {
        this.kind = kind;
        this.elem = elem;
        this.length = length;
    }

    public static IrType pointerTo(IrType elem) {
        return new IrType(Kind.PTR, elem, 0);
    }

    public static IrType arrayOf(int length, IrType elem) {
        return new IrType(Kind.ARRAY, elem, length);
    }

    public boolean isPointer() { return kind == Kind.PTR; }
    public boolean isArray()   { return kind == Kind.ARRAY; }
    public boolean isInteger() { return kind == Kind.I32 || kind == Kind.I8; }

    /** 指针指向的类型；非指针返回 null。 */
    public IrType pointee() { return kind == Kind.PTR ? elem : null; }

    /** 单个元素在目标机上的大小：i32/指针 4 字节，i8 1 字节。 */
    public int sizeInBytes() {
        switch (kind) {
            case I32: case PTR: return 4;
            case I8:  return 1;
            case ARRAY: return length * elem.sizeInBytes();
            default: return 0;
        }
    }

    /** LLVM 文本表示（类型化指针）。 */
    public String llvmName() {
        switch (kind) {
            case I32:  return "i32";
            case I8:   return "i8";
            case VOID: return "void";
            case PTR:  return elem.llvmName() + "*";
            case ARRAY: return "[" + length + " x " + elem.llvmName() + "]";
            default: throw new IllegalStateException("bad type " + kind);
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof IrType)) return false;
        IrType t = (IrType) o;
        if (kind != t.kind || length != t.length) return false;
        return Objects.equals(elem, t.elem);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, elem, length);
    }

    @Override
    public String toString() { return llvmName(); }
}
