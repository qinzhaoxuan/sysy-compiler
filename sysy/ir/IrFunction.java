package sysy.ir;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 一个函数：形参 + 基本块序列；临时值/标签/局部名编号由本对象统一分配。 */
public final class IrFunction {

    public final String name;
    public final IrType retType;
    public final List<IrParam> params = new ArrayList<>();
    public final List<IrBasicBlock> blocks = new ArrayList<>();
    public final IrBasicBlock entry;

    private int nextTemp = 0;
    private int nextBlock = 0;
    private final Set<String> localNames = new HashSet<>();

    public IrFunction(String name, IrType retType) {
        this.name = name;
        this.retType = retType;
        this.entry = new IrBasicBlock("entry");
        this.entry.function = this;
        this.blocks.add(entry);
    }

    public IrParam addParam(String baseName, IrType type) {
        IrParam p = new IrParam(uniqueName(baseName), params.size(), type);
        params.add(p);
        return p;
    }

    public IrTemp newTemp(IrType type) {
        return new IrTemp(nextTemp++, type);
    }

    public IrBasicBlock newBlock() {
        IrBasicBlock b = new IrBasicBlock("L" + nextBlock++);
        b.function = this;
        blocks.add(b);
        return b;
    }

    /** 保证函数内的局部名（alloca、形参）唯一。 */
    public String uniqueName(String base) {
        String name = base;
        int k = 1;
        while (!localNames.add(name)) {
            name = base + "." + (k++);
        }
        return name;
    }

    @Override
    public String toString() { return name; }
}
