package sysy.ir;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 中间代码不变量检查（编译器自检）。
 *
 * <p>重点检查类型化指针环境下最容易出错的地方：load/store 的地址元素类型、
 * GEP 的元素类型、调用实参与形参类型、返回类型、块终结指令。验证失败说明
 * 中端有 bug，直接抛异常，不输出目标代码。
 */
public final class IrVerifier {

    private static final Set<String> RUNTIME = new HashSet<>(Arrays.asList(
            "get_int", "get_char", "get_string", "put_int", "put_char", "put_string"));

    private IrVerifier() {
    }

    public static void verify(IrModule module) {
        Set<String> names = new HashSet<>();
        for (IrGlobal g : module.globals) {
            check(names.add(g.name), "duplicate global name: " + g.name);
            int expect = g.allocType.isArray() ? g.allocType.length : 1;
            check(g.init.length == expect, "global " + g.name + " init length " + g.init.length
                    + " != " + expect);
        }
        for (IrFunction f : module.functions) {
            check(names.add(f.name), "duplicate global/function name: " + f.name);
            verifyFunction(f, module);
        }
    }

    private static void verifyFunction(IrFunction f, IrModule module) {
        check(f.retType != null, "function " + f.name + " has no return type");
        check(!f.blocks.isEmpty() && f.entry != null, "function " + f.name + " has no entry block");
        Set<IrBasicBlock> blockSet = new HashSet<>(f.blocks);
        for (int i = 0; i < f.params.size(); i++) {
            IrParam p = f.params.get(i);
            check(p.index == i, "param index mismatch in " + f.name);
            check(p.type != null && p.type != IrType.VOID, "bad param type in " + f.name);
        }
        for (IrBasicBlock b : f.blocks) {
            check(b.insts.size() > 0, "empty block " + b.label + " in " + f.name);
            check(b.insts.get(b.insts.size() - 1).isTerminator(),
                    "block " + b.label + " in " + f.name + " has no terminator");
            for (int i = 0; i < b.insts.size(); i++) {
                IrInstruction inst = b.insts.get(i);
                check(!inst.isTerminator() || i == b.insts.size() - 1,
                        "terminator not last in " + f.name + "." + b.label);
                if (inst.op == IrOp.ALLOCA) {
                    check(b == f.entry, "alloca outside entry block in " + f.name);
                }
                verifyInstruction(inst, f, module, blockSet);
            }
        }
    }

    private static void verifyInstruction(IrInstruction inst, IrFunction f,
                                          IrModule module, Set<IrBasicBlock> blocks) {
        String where = f.name + ": " + inst;
        switch (inst.op) {
            case ALLOCA:
                check(inst.result instanceof IrLocal, "alloca result not local: " + where);
                check(inst.allocType != null && inst.allocType != IrType.VOID,
                        "bad alloca type: " + where);
                break;
            case LOAD:
                check(inst.result instanceof IrTemp && inst.result.type.equals(inst.type), "bad load result: " + where);
                check(inst.a != null && inst.a.type.isPointer()
                        && inst.a.type.pointee().equals(inst.type), "load address type mismatch: " + where);
                break;
            case STORE:
                check(inst.a != null && inst.a.type.equals(inst.type), "store value type mismatch: " + where);
                check(inst.b != null && inst.b.type.isPointer()
                        && inst.b.type.pointee().equals(inst.type), "store address type mismatch: " + where);
                break;
            case GEP: {
                check(inst.result instanceof IrTemp, "gep result not temp: " + where);
                check(inst.a != null && inst.a.type.isPointer(), "gep base not pointer: " + where);
                check(inst.b != null && inst.b.type == IrType.I32, "gep index not i32: " + where);
                IrType pointee = inst.a.type.pointee();
                IrType elem = pointee.isArray() ? pointee.elem : pointee;
                check(inst.result.type.equals(IrType.pointerTo(elem)), "gep result type mismatch: " + where);
                break;
            }
            case BIN:
                check(inst.result instanceof IrTemp && inst.result.type.isInteger(), "bad bin result: " + where);
                check(inst.a != null && inst.b != null
                        && inst.a.type.equals(inst.b.type) && inst.a.type.equals(inst.result.type),
                        "bin operand type mismatch: " + where);
                check(("add".equals(inst.pred) || "sub".equals(inst.pred) || "mul".equals(inst.pred)
                        || "sdiv".equals(inst.pred) || "srem".equals(inst.pred)
                        || "udiv".equals(inst.pred) || "urem".equals(inst.pred)),
                        "bad bin op: " + where);
                break;
            case ICMP:
                check(inst.result instanceof IrTemp && inst.result.type == IrType.I32, "bad icmp result: " + where);
                check(inst.a != null && inst.b != null && inst.a.type.equals(inst.b.type)
                        && inst.a.type.isInteger(), "icmp operand type mismatch: " + where);
                check(predicateMatches(inst.pred, inst.a.type), "icmp predicate/type mismatch: " + where);
                break;
            case ZEXT:
                check(inst.a != null && inst.a.type == IrType.I8 && inst.type == IrType.I32,
                        "bad zext types: " + where);
                break;
            case TRUNC:
                check(inst.a != null && inst.a.type == IrType.I32 && inst.type == IrType.I8,
                        "bad trunc types: " + where);
                break;
            case CALL:
                verifyCall(inst, f, module, where);
                break;
            case BR:
                check(inst.target != null && blocks.contains(inst.target), "bad br target: " + where);
                break;
            case COND_BR:
                check(inst.a != null && inst.a.type.isInteger(), "bad condbr condition: " + where);
                check(inst.targetTrue != null && inst.targetFalse != null
                        && blocks.contains(inst.targetTrue) && blocks.contains(inst.targetFalse),
                        "bad condbr target: " + where);
                break;
            case RET:
                check(inst.type == f.retType, "ret type mismatch: " + where);
                if (f.retType == IrType.VOID) {
                    check(inst.a == null, "void ret has value: " + where);
                } else {
                    check(inst.a != null && inst.a.type.equals(f.retType), "ret value type mismatch: " + where);
                }
                break;
            case UNREACHABLE:
                break;
            default:
                throw new IllegalStateException("verifier: unknown op " + where);
        }
    }

    private static boolean predicateMatches(String pred, IrType type) {
        if (pred == null) return false;
        if ("eq".equals(pred) || "ne".equals(pred)) return true;
        if (type == IrType.I8) {
            return "ult".equals(pred) || "ule".equals(pred) || "ugt".equals(pred) || "uge".equals(pred);
        }
        return "slt".equals(pred) || "sle".equals(pred) || "sgt".equals(pred) || "sge".equals(pred);
    }

    private static void verifyCall(IrInstruction inst, IrFunction f, IrModule module, String where) {
        List<IrValue> args = inst.args;
        check(args != null, "call without args list: " + where);
        if (inst.callee != null) {
            check(module.functions.contains(inst.callee), "call to unknown function: " + where);
            check(inst.type == inst.callee.retType, "call return type mismatch: " + where);
            check(args.size() == inst.callee.params.size(), "call arg count mismatch: " + where);
            for (int i = 0; i < args.size(); i++) {
                check(args.get(i).type.equals(inst.callee.params.get(i).type),
                        "call arg " + i + " type mismatch: " + where);
            }
        } else {
            check(inst.runtime != null && RUNTIME.contains(inst.runtime), "unknown runtime call: " + where);
            checkRuntimeSignature(inst.runtime, args, inst.type, where);
        }
        if (inst.result == null) {
            check(inst.type == IrType.VOID, "non-void call without result: " + where);
        } else {
            check(inst.result instanceof IrTemp && inst.result.type.equals(inst.type),
                    "call result type mismatch: " + where);
        }
    }

    private static void checkRuntimeSignature(String name, List<IrValue> args, IrType ret, String where) {
        if ("get_int".equals(name)) {
            check(ret == IrType.I32 && args.isEmpty(), "get_int signature: " + where);
        } else if ("get_char".equals(name)) {
            check(ret == IrType.I8 && args.isEmpty(), "get_char signature: " + where);
        } else if ("get_string".equals(name)) {
            check(ret == IrType.VOID && args.size() == 2
                    && args.get(0).type.equals(IrType.pointerTo(IrType.I8))
                    && args.get(1).type == IrType.I32, "get_string signature: " + where);
        } else if ("put_int".equals(name)) {
            check(ret == IrType.VOID && args.size() == 1 && args.get(0).type == IrType.I32,
                    "put_int signature: " + where);
        } else if ("put_char".equals(name)) {
            check(ret == IrType.VOID && args.size() == 1 && args.get(0).type == IrType.I8,
                    "put_char signature: " + where);
        } else if ("put_string".equals(name)) {
            check(ret == IrType.VOID && args.size() == 1
                    && args.get(0).type.equals(IrType.pointerTo(IrType.I8)),
                    "put_string signature: " + where);
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("IR verification failed: " + message);
    }
}
