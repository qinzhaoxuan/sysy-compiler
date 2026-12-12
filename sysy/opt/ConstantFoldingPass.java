package sysy.opt;

import sysy.ir.IrBasicBlock;
import sysy.ir.IrConst;
import sysy.ir.IrFunction;
import sysy.ir.IrInstruction;
import sysy.ir.IrModule;
import sysy.ir.IrOp;
import sysy.ir.IrTemp;
import sysy.ir.IrType;
import sysy.ir.IrValue;

import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * 局部常量折叠：纯算术、比较、类型转换在操作数都是常量时直接算出结果，
 * 删除该指令并把所有使用处替换成常量。
 *
 * <p>只折叠没有副作用、且结果值只由操作数决定的指令；除法/取余遇 0 不折叠，
 * 避免改变“会触发异常”的程序行为。该 pass 不跨基本块做数据流分析，保守且安全。
 */
public final class ConstantFoldingPass implements IrPass {

    @Override
    public String name() { return "constant-folding"; }

    @Override
    public void run(IrModule module) {
        for (IrFunction f : module.functions) {
            Map<IrTemp, IrConst> constants = new IdentityHashMap<>();
            for (IrBasicBlock b : f.blocks) {
                Iterator<IrInstruction> it = b.insts.iterator();
                while (it.hasNext()) {
                    IrInstruction inst = it.next();
                    replaceOperands(inst, constants);
                    IrConst folded = fold(inst);
                    if (folded != null && inst.result instanceof IrTemp) {
                        constants.put((IrTemp) inst.result, folded);
                        it.remove();
                    }
                }
            }
        }
    }

    private void replaceOperands(IrInstruction inst, Map<IrTemp, IrConst> constants) {
        IrConst a = inst.a instanceof IrTemp ? constants.get(inst.a) : null;
        if (a != null) inst.a = a;
        IrConst b = inst.b instanceof IrTemp ? constants.get(inst.b) : null;
        if (b != null) inst.b = b;
        if (inst.args != null) {
            for (int i = 0; i < inst.args.size(); i++) {
                IrValue v = inst.args.get(i);
                if (v instanceof IrTemp && constants.containsKey(v)) {
                    inst.args.set(i, constants.get(v));
                }
            }
        }
    }

    private IrConst fold(IrInstruction inst) {
        if (inst.op == IrOp.BIN) {
            if (!(inst.a instanceof IrConst) || !(inst.b instanceof IrConst)) return null;
            IrConst x = (IrConst) inst.a, y = (IrConst) inst.b;
            IrType t = inst.result.type;
            if (!t.isInteger()) return null;
            int r;
            if ("add".equals(inst.pred)) {
                r = x.value + y.value;
            } else if ("sub".equals(inst.pred)) {
                r = x.value - y.value;
            } else if ("mul".equals(inst.pred)) {
                r = x.value * y.value;
            } else if ("sdiv".equals(inst.pred)) {
                if (y.value == 0 || (x.value == Integer.MIN_VALUE && y.value == -1)) return null;
                r = x.value / y.value;
            } else if ("srem".equals(inst.pred)) {
                if (y.value == 0 || (x.value == Integer.MIN_VALUE && y.value == -1)) return null;
                r = x.value % y.value;
            } else if ("udiv".equals(inst.pred)) {
                int ux = x.value & 0xff, uy = y.value & 0xff;
                if (uy == 0) return null;
                r = ux / uy;
            } else if ("urem".equals(inst.pred)) {
                int ux = x.value & 0xff, uy = y.value & 0xff;
                if (uy == 0) return null;
                r = ux % uy;
            } else {
                return null;
            }
            return new IrConst(r, t);
        }
        if (inst.op == IrOp.ICMP) {
            if (!(inst.a instanceof IrConst) || !(inst.b instanceof IrConst)) return null;
            IrConst x = (IrConst) inst.a, y = (IrConst) inst.b;
            boolean unsigned = (x.type == IrType.I8);
            long a = unsigned ? (x.value & 0xffL) : x.value;
            long b = unsigned ? (y.value & 0xffL) : y.value;
            String p = inst.pred;
            boolean r;
            if ("eq".equals(p)) r = (a == b);
            else if ("ne".equals(p)) r = (a != b);
            else if ("slt".equals(p) || "ult".equals(p)) r = a < b;
            else if ("sgt".equals(p) || "ugt".equals(p)) r = a > b;
            else if ("sle".equals(p) || "ule".equals(p)) r = a <= b;
            else if ("sge".equals(p) || "uge".equals(p)) r = a >= b;
            else return null;
            return IrConst.i32(r ? 1 : 0);
        }
        if (inst.op == IrOp.ZEXT) {
            if (!(inst.a instanceof IrConst)) return null;
            return IrConst.i32(((IrConst) inst.a).value & 0xff);
        }
        if (inst.op == IrOp.TRUNC) {
            if (!(inst.a instanceof IrConst)) return null;
            return IrConst.i8(((IrConst) inst.a).value & 0xff);
        }
        return null;
    }
}
