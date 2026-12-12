package sysy.ir;

import java.util.ArrayList;
import java.util.List;

/** 基本块：指令顺序表，最后一个必须是终结指令。 */
public final class IrBasicBlock {

    public final String label;
    public final List<IrInstruction> insts = new ArrayList<>();
    public IrFunction function;

    public IrBasicBlock(String label) {
        this.label = label;
    }

    public void add(IrInstruction inst) {
        inst.parent = this;
        insts.add(inst);
    }

    public void insert(int index, IrInstruction inst) {
        inst.parent = this;
        insts.add(index, inst);
    }

    public boolean terminated() {
        return !insts.isEmpty() && insts.get(insts.size() - 1).isTerminator();
    }

    public IrInstruction terminator() {
        return terminated() ? insts.get(insts.size() - 1) : null;
    }

    @Override
    public String toString() { return label; }
}
