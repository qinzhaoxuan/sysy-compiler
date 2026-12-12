package sysy.ir;

import sysy.lexer.Token;
import sysy.lexer.TokenType;
import sysy.parser.ASTNode;
import sysy.parser.AstType;
import sysy.semantic.Symbol;
import sysy.semantic.TypeName;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 语义标注后的 AST → 中间代码（内存模型，不强制 SSA）。
 *
 * <p>设计要点：
 * <ul>
 *   <li>所有局部变量/局部数组/形参都在 entry 块 alloca，用 load/store 访问；</li>
 *   <li>每个表达式结果放进新的临时值，便于后续优化；</li>
 *   <li>短路 && / || 用基本块 + 结果槽实现，不引入 phi；</li>
 *   <li>if/while/switch 都生成显式控制流，switch 保留 C 风格的贯穿语义；</li>
 *   <li>printf 先求值全部实参，再按格式串展开成 put_* 调用。</li>
 * </ul>
 *
 * <p>本类不重复做语义检查：只接受语义阶段无错误的 AST。遇到缺失标注时
 * 抛 {@link IllegalStateException}（视为编译器 bug）。
 */
public final class IrBuilder {

    private final ASTNode compUnit;
    private final IrModule module = new IrModule();

    private final Map<Symbol, IrLocal> localSlots = new HashMap<>();
    private final Map<Symbol, IrGlobal> globalSlots = new HashMap<>();
    private final Set<Symbol> arrayParams = new HashSet<>();

    private IrFunction func;
    private IrBasicBlock cur;
    private final Deque<IrBasicBlock> breakTargets = new ArrayDeque<>();
    private final Deque<IrBasicBlock> continueTargets = new ArrayDeque<>();
    private int staticCounter = 0;

    public IrBuilder(ASTNode compUnit) {
        this.compUnit = compUnit;
    }

    public IrModule build() {
        for (ASTNode child : compUnit.children) {
            String t = child.nodeType;
            if (AstType.DECL.equals(t)) {
                genGlobalDecl(child);
            } else if (AstType.FUNC_DEF.equals(t)) {
                genFuncDef(child);
            } else if (AstType.MAIN_FUNC_DEF.equals(t)) {
                genMainFuncDef(child);
            }
        }
        return module;
    }

    // ==================== 类型 ====================

    private static IrType irType(String baseType) {
        return TypeName.CHAR.equals(baseType) ? IrType.I8 : IrType.I32;
    }

    private static IrType elemType(Symbol s) {
        return irType(s.baseType);
    }

    private static boolean isVoid(String baseType) {
        return TypeName.VOID.equals(baseType);
    }

    // ==================== 全局声明 ====================

    private void genGlobalDecl(ASTNode decl) {
        // Decl 的孩子是 ConstDecl / VarDecl；真正的定义在它们内部（ConstDef / VarDef）
        for (ASTNode d : decl.children) {
            if (AstType.CONST_DECL.equals(d.nodeType)) {
                for (int i = 1; i < d.children.size(); i++) {
                    if (AstType.CONST_DEF.equals(d.children.get(i).nodeType)) genGlobalDef(d.children.get(i));
                }
            } else if (AstType.VAR_DECL.equals(d.nodeType)) {
                for (int i = 1; i < d.children.size(); i++) {
                    if (AstType.VAR_DEF.equals(d.children.get(i).nodeType)) genGlobalDef(d.children.get(i));
                }
            }
        }
    }

    private void genGlobalDef(ASTNode def) {
        Symbol s = def.symbol;
        if (s == null) return;
        IrType elem = elemType(s);
        if (s.isArray) {
            int len = arrayLengthOf(def);
            int[] vals = evalArrayInit(def, s, len);
            s.arrayLength = len;
            if (s.isConst) s.constArray = vals;
            IrGlobal g = new IrGlobal(s.name, IrType.arrayOf(len, elem), s.isStatic, s.isConst, vals);
            module.addGlobal(g);
            globalSlots.put(s, g);
        } else {
            int val = evalScalarInit(def, s);
            if (s.isConst) {
                s.constValue = val;           // 标量常量不分配存储，使用处折叠
                return;
            }
            IrGlobal g = new IrGlobal(s.name, elem, s.isStatic, false, new int[]{val});
            module.addGlobal(g);
            globalSlots.put(s, g);
        }
    }

    /** 数组长度 ConstExp 求值；语义阶段已保证是 int 常量表达式。 */
    private int arrayLengthOf(ASTNode def) {
        for (ASTNode c : def.children) {
            if (AstType.CONST_EXP.equals(c.nodeType)) {
                Integer v = ConstEvaluator.evalInt(c);
                return (v == null || v < 0) ? 0 : v;
            }
        }
        return 0;
    }

    private ASTNode findInit(ASTNode def) {
        for (ASTNode c : def.children) {
            if (AstType.INIT_VAL.equals(c.nodeType) || AstType.CONST_INIT_VAL.equals(c.nodeType)) {
                return c;
            }
        }
        return null;
    }

    private int[] evalArrayInit(ASTNode def, Symbol s, int len) {
        int[] vals = new int[len];
        ASTNode init = findInit(def);
        if (init == null) return vals;
        boolean isChar = TypeName.CHAR.equals(s.baseType);
        if (AstType.InitKind.STRING.equals(init.kind)) {
            byte[] bytes = ConstEvaluator.decodeString(init.token != null ? init.token.getValue() : null);
            for (int i = 0; i < len; i++) {
                vals[i] = i < bytes.length ? (bytes[i] & 0xff) : 0;
            }
            return vals;
        }
        if (AstType.InitKind.BRACE.equals(init.kind)) {
            for (int i = 0; i < len; i++) {
                if (i >= init.children.size()) break;
                ConstEvaluator.ConstVal v = ConstEvaluator.eval(init.children.get(i));
                if (v != null) vals[i] = isChar ? (v.value & 0xff) : v.value;
            }
        }
        return vals;
    }

    private int evalScalarInit(ASTNode def, Symbol s) {
        ASTNode init = findInit(def);
        if (init == null || init.kind != null || init.children.size() != 1) return 0;
        ConstEvaluator.ConstVal v = ConstEvaluator.eval(init.children.get(0));
        if (v == null) return 0;
        return TypeName.CHAR.equals(s.baseType) ? (v.value & 0xff) : v.value;
    }

    // ==================== 函数 ====================

    private void genFuncDef(ASTNode node) {
        IrType retType = isVoid(node.declType) ? IrType.VOID : irType(node.declType);
        func = new IrFunction(node.name, retType);
        module.addFunction(func);
        cur = func.entry;
        localSlots.clear();
        arrayParams.clear();
        breakTargets.clear();
        continueTargets.clear();

        for (ASTNode child : node.children) {
            if (!AstType.FUNC_F_PARAMS.equals(child.nodeType)) continue;
            for (ASTNode p : child.children) {
                if (!AstType.FUNC_F_PARAM.equals(p.nodeType)) continue;
                Symbol ps = p.symbol;
                if (ps == null) continue;
                IrType vt = ps.isArray ? IrType.pointerTo(irType(ps.baseType)) : irType(ps.baseType);
                IrParam param = func.addParam(ps.name + "." + ps.scopeId, vt);
                IrLocal slot = new IrLocal(func.uniqueName(ps.name + "." + ps.scopeId + ".addr"), vt);
                emitAlloca(slot);
                localSlots.put(ps, slot);
                if (ps.isArray) arrayParams.add(ps);
                emitStore(param, slot, vt);
            }
        }

        ASTNode block = findBlock(node);
        if (block != null) genBlock(block);
        finishFunction();
    }

    private void genMainFuncDef(ASTNode node) {
        func = new IrFunction("main", IrType.I32);
        module.addFunction(func);
        cur = func.entry;
        localSlots.clear();
        arrayParams.clear();
        breakTargets.clear();
        continueTargets.clear();
        ASTNode block = findBlock(node);
        if (block != null) genBlock(block);
        finishFunction();
    }

    private ASTNode findBlock(ASTNode node) {
        for (ASTNode c : node.children) {
            if (AstType.BLOCK.equals(c.nodeType)) return c;
        }
        return null;
    }

    private void finishFunction() {
        if (!cur.terminated()) {
            if (func.retType == IrType.VOID) {
                cur.add(IrInstruction.ret(null, IrType.VOID));
            } else {
                cur.add(IrInstruction.ret(IrConst.zero(func.retType), func.retType));
            }
        }
        func = null;
        cur = null;
    }

    // ==================== 基本块与指令发射 ====================

    private IrBasicBlock newBlock() {
        return func.newBlock();
    }

    private void startBlock(IrBasicBlock b) {
        cur = b;
    }

    private void emit(IrInstruction inst) {
        if (cur == null || cur.terminated()) {
            throw new IllegalStateException("emit into terminated block: " + inst);
        }
        cur.add(inst);
    }

    /** alloca 统一插到 entry 块开头（LLVM 的惯例；MIPS 只按槽位分配）。 */
    private void emitAlloca(IrLocal local) {
        IrInstruction inst = IrInstruction.alloca(local);
        inst.parent = func.entry;
        func.entry.insert(0, inst);
    }

    private void emitStore(IrValue value, IrValue addr, IrType valueType) {
        if (value == null || addr == null) return;
        emit(IrInstruction.store(value, addr, valueType));
    }

    private IrValue emitLoad(IrValue addr, IrType loadedType) {
        IrTemp t = func.newTemp(loadedType);
        emit(IrInstruction.load(t, addr, loadedType));
        return t;
    }

    private IrTemp emitBinary(String opName, IrValue left, IrValue right, IrType type) {
        IrTemp t = func.newTemp(type);
        emit(IrInstruction.bin(opName, t, left, right));
        return t;
    }

    private IrValue emitIcmp(String pred, IrValue left, IrValue right) {
        IrTemp t = func.newTemp(IrType.I32);
        emit(IrInstruction.icmp(pred, t, left, right));
        return t;
    }

    private IrValue emitCondBr(IrValue cond, IrBasicBlock t, IrBasicBlock f) {
        emit(IrInstruction.condBr(cond, t, f));
        return cond;
    }

    // ==================== 语句 ====================

    private void genBlock(ASTNode block) {
        for (ASTNode item : block.children) {
            if (cur.terminated()) break;          // 不可达语句不再生成
            if (!AstType.BLOCK_ITEM.equals(item.nodeType) || item.children.isEmpty()) continue;
            ASTNode only = item.children.get(0);
            if (AstType.DECL.equals(only.nodeType)) {
                genLocalDecl(only);
            } else if (AstType.STMT.equals(only.nodeType)) {
                genStmt(only);
            }
        }
    }

    private void genLocalDecl(ASTNode decl) {
        for (ASTNode d : decl.children) {
            if (AstType.CONST_DECL.equals(d.nodeType)) {
                for (int i = 1; i < d.children.size(); i++) {
                    if (AstType.CONST_DEF.equals(d.children.get(i).nodeType)) genLocalDef(d.children.get(i));
                }
            } else if (AstType.VAR_DECL.equals(d.nodeType)) {
                for (int i = 1; i < d.children.size(); i++) {
                    if (AstType.VAR_DEF.equals(d.children.get(i).nodeType)) genLocalDef(d.children.get(i));
                }
            }
        }
    }

    private void genLocalDef(ASTNode def) {
        Symbol s = def.symbol;
        if (s == null) return;
        IrType elem = elemType(s);

        if (s.isStatic) {
            // static 局部：模块级全局存储；初值必须是常量，没写就为 0
            if (s.isArray) {
                int len = arrayLengthOf(def);
                int[] vals = evalArrayInit(def, s, len);
                s.arrayLength = len;
                if (s.isConst) s.constArray = vals;
                IrGlobal g = new IrGlobal(staticName(s), IrType.arrayOf(len, elem), true, s.isConst, vals);
                module.addGlobal(g);
                globalSlots.put(s, g);
            } else {
                int val = evalScalarInit(def, s);
                if (s.isConst) s.constValue = val;
                IrGlobal g = new IrGlobal(staticName(s), elem, true, s.isConst, new int[]{val});
                module.addGlobal(g);
                globalSlots.put(s, g);
            }
            return;
        }

        if (s.isConst && !s.isArray) {
            s.constValue = evalScalarInit(def, s);
            return;                                // 不分配存储
        }

        if (s.isArray) {
            int len = arrayLengthOf(def);
            s.arrayLength = len;
            IrLocal slot = new IrLocal(func.uniqueName(localBaseName(s)), IrType.arrayOf(len, elem));
            emitAlloca(slot);
            localSlots.put(s, slot);
            if (s.isConst) s.constArray = evalArrayInit(def, s, len);
            ASTNode init = findInit(def);
            if (init != null) genArrayInit(slot, init, elem, len);
        } else {
            IrLocal slot = new IrLocal(func.uniqueName(localBaseName(s)), elem);
            emitAlloca(slot);
            localSlots.put(s, slot);
            ASTNode init = findInit(def);
            if (init != null && init.kind == null && init.children.size() == 1) {
                IrValue v = genExpr(init.children.get(0));
                emitStore(v, slot, elem);
            }
        }
    }

    private String staticName(Symbol s) {
        return ".static." + func.name + "." + s.name + "." + (staticCounter++);
    }

    private String localBaseName(Symbol s) {
        return s.name + "." + s.scopeId;
    }

    private void genArrayInit(IrLocal slot, ASTNode init, IrType elem, int len) {
        if (AstType.InitKind.STRING.equals(init.kind)) {
            byte[] bytes = ConstEvaluator.decodeString(init.token != null ? init.token.getValue() : null);
            for (int i = 0; i < len; i++) {
                int v = i < bytes.length ? (bytes[i] & 0xff) : 0;
                IrValue addr = arrayElementAddr(slot, IrConst.i32(i), elem);
                emitStore(IrConst.i8(v), addr, elem);
            }
            return;
        }
        if (!AstType.InitKind.BRACE.equals(init.kind)) return;   // 单个表达式初始化数组属语义错误
        for (int i = 0; i < len; i++) {
            IrValue v = (i < init.children.size())
                    ? genExpr(init.children.get(i))
                    : IrConst.zero(elem);
            IrValue addr = arrayElementAddr(slot, IrConst.i32(i), elem);
            emitStore(v, addr, elem);
        }
    }

    private IrValue arrayElementAddr(IrValue arrayBase, IrValue index, IrType elem) {
        IrTemp t = func.newTemp(IrType.pointerTo(elem));
        emit(IrInstruction.gep(t, arrayBase, index));
        return t;
    }

    private void genStmt(ASTNode stmt) {
        String kind = stmt.kind;

        if (AstType.StmtKind.ASSIGN.equals(kind)) {
            ASTNode lval = null, exp = null;
            for (ASTNode c : stmt.children) {
                if (AstType.L_VAL.equals(c.nodeType) && lval == null) lval = c;
                else if (AstType.EXP.equals(c.nodeType) && exp == null) exp = c;
            }
            if (lval == null) return;
            IrValue addr = genAddr(lval);
            if (addr == null) return;
            IrValue v = (exp != null) ? genExpr(exp) : IrConst.i32(0);
            emitStore(v, addr, v.type);
            return;
        }

        if (AstType.StmtKind.IF.equals(kind)) {
            ASTNode cond = null, thenStmt = null, elseStmt = null;
            for (ASTNode c : stmt.children) {
                if (AstType.COND.equals(c.nodeType) && cond == null) cond = c;
                else if (AstType.STMT.equals(c.nodeType)) {
                    if (thenStmt == null) thenStmt = c;
                    else elseStmt = c;
                }
            }
            if (cond == null) return;
            IrBasicBlock thenB = newBlock();
            if (elseStmt != null) {
                IrBasicBlock elseB = newBlock();
                IrBasicBlock endB = newBlock();
                genCond(cond, thenB, elseB);
                startBlock(thenB);
                genStmt(thenStmt);
                if (!cur.terminated()) emit(IrInstruction.br(endB));
                startBlock(elseB);
                genStmt(elseStmt);
                if (!cur.terminated()) emit(IrInstruction.br(endB));
                startBlock(endB);
            } else {
                IrBasicBlock endB = newBlock();
                genCond(cond, thenB, endB);
                startBlock(thenB);
                genStmt(thenStmt);
                if (!cur.terminated()) emit(IrInstruction.br(endB));
                startBlock(endB);
            }
            return;
        }

        if (AstType.StmtKind.WHILE.equals(kind)) {
            ASTNode cond = null, body = null;
            for (ASTNode c : stmt.children) {
                if (AstType.COND.equals(c.nodeType) && cond == null) cond = c;
                else if (AstType.STMT.equals(c.nodeType) && body == null) body = c;
            }
            if (cond == null) return;
            IrBasicBlock condB = newBlock();
            IrBasicBlock bodyB = newBlock();
            IrBasicBlock endB = newBlock();
            emit(IrInstruction.br(condB));
            startBlock(condB);
            genCond(cond, bodyB, endB);
            startBlock(bodyB);
            breakTargets.push(endB);
            continueTargets.push(condB);
            genStmt(body);
            continueTargets.pop();
            breakTargets.pop();
            if (!cur.terminated()) emit(IrInstruction.br(condB));
            startBlock(endB);
            return;
        }

        if (AstType.StmtKind.SWITCH.equals(kind)) {
            genSwitch(stmt);
            return;
        }

        if (AstType.StmtKind.BREAK.equals(kind)) {
            if (!breakTargets.isEmpty()) emit(IrInstruction.br(breakTargets.peek()));
            return;
        }

        if (AstType.StmtKind.CONTINUE.equals(kind)) {
            if (!continueTargets.isEmpty()) emit(IrInstruction.br(continueTargets.peek()));
            return;
        }

        if (AstType.StmtKind.RETURN.equals(kind)) {
            ASTNode exp = null;
            for (ASTNode c : stmt.children) {
                if (AstType.EXP.equals(c.nodeType)) { exp = c; break; }
            }
            IrValue v = (exp != null) ? genExpr(exp) : null;
            if (v == null && func.retType != IrType.VOID) v = IrConst.zero(func.retType);
            emit(IrInstruction.ret(v, func.retType));
            return;
        }

        if (AstType.StmtKind.PRINTF.equals(kind)) {
            genPrintf(stmt);
            return;
        }

        // 其余：Block 或 [Exp] ';'
        for (ASTNode c : stmt.children) {
            if (AstType.BLOCK.equals(c.nodeType)) genBlock(c);
            else if (AstType.STMT.equals(c.nodeType)) genStmt(c);
            else if (AstType.EXP.equals(c.nodeType)) genExpr(c);
        }
    }

    // ==================== switch ====================

    private void genSwitch(ASTNode stmt) {
        ASTNode selExp = null;
        List<ASTNode> cases = new ArrayList<>();
        for (ASTNode c : stmt.children) {
            if (AstType.EXP.equals(c.nodeType) && selExp == null) selExp = c;
            else if (AstType.CASE_STMT.equals(c.nodeType)) cases.add(c);
        }
        IrValue sel = genExpr(selExp);
        if (sel == null) sel = IrConst.i32(0);

        IrBasicBlock endB = newBlock();
        List<IrBasicBlock> caseBlocks = new ArrayList<>();
        IrBasicBlock defaultB = null;
        for (ASTNode cs : cases) {
            IrBasicBlock b = newBlock();
            caseBlocks.add(b);
            if (AstType.CaseKind.DEFAULT.equals(cs.kind)) defaultB = b;
        }

        // dispatch 链：按源码顺序比较各个 case；全部不匹配跳到 default/end
        for (int i = 0; i < cases.size(); i++) {
            ASTNode cs = cases.get(i);
            if (AstType.CaseKind.DEFAULT.equals(cs.kind)) continue;
            IrBasicBlock nextB = newBlock();
            IrConst c = caseConstant(cs, sel.type);
            IrValue cmp = emitIcmp("eq", sel, c);
            emitCondBr(cmp, caseBlocks.get(i), nextB);
            startBlock(nextB);
        }
        emit(IrInstruction.br(defaultB != null ? defaultB : endB));

        // case 体：按源码顺序，未 break/return 时贯穿到下一个
        for (int i = 0; i < cases.size(); i++) {
            startBlock(caseBlocks.get(i));
            breakTargets.push(endB);
            for (ASTNode c : cases.get(i).children) {
                if (AstType.STMT.equals(c.nodeType) && !cur.terminated()) genStmt(c);
            }
            breakTargets.pop();
            if (!cur.terminated()) {
                IrBasicBlock next = (i + 1 < caseBlocks.size()) ? caseBlocks.get(i + 1) : endB;
                emit(IrInstruction.br(next));
            }
        }
        startBlock(endB);
    }

    private IrConst caseConstant(ASTNode caseStmt, IrType selType) {
        for (ASTNode c : caseStmt.children) {
            if (AstType.NUMBER.equals(c.nodeType) && c.token != null) {
                boolean isCharLit = TokenType.CHARCON.equals(c.token.getType());
                int v = isCharLit ? ConstEvaluator.charValue(c.token.getValue())
                                  : ConstEvaluator.intValue(c.token.getValue());
                return new IrConst(v, selType);
            }
        }
        return IrConst.zero(selType);
    }

    // ==================== printf ====================

    private void genPrintf(ASTNode stmt) {
        List<IrValue> args = new ArrayList<>();
        for (ASTNode c : stmt.children) {
            if (AstType.EXP.equals(c.nodeType)) args.add(genExpr(c));
        }
        byte[] fmt = ConstEvaluator.decodeString(stmt.formatStr);
        ByteArrayOutputStream seg = new ByteArrayOutputStream();
        int argIndex = 0;
        for (int i = 0; i < fmt.length; i++) {
            int c = fmt[i] & 0xff;
            if (c == '%' && i + 1 < fmt.length) {
                int sp = fmt[i + 1] & 0xff;
                if (sp == 'd' || sp == 'c' || sp == 's') {
                    i++;
                    flushText(seg);
                    IrValue v = argIndex < args.size() ? args.get(argIndex) : IrConst.i32(0);
                    argIndex++;
                    if (sp == 'd') {
                        emitRuntimeCall("put_int", v, IrType.VOID);
                    } else if (sp == 'c') {
                        emitRuntimeCall("put_char", v, IrType.VOID);
                    } else {
                        emitRuntimeCall("put_string", v, IrType.VOID);
                    }
                    continue;
                }
            }
            seg.write(c);
        }
        flushText(seg);
    }

    private void flushText(ByteArrayOutputStream seg) {
        if (seg.size() == 0) return;
        IrString s = module.internString(seg.toByteArray());
        seg.reset();
        IrValue ptr = stringPointer(s);
        emitRuntimeCall("put_string", ptr, IrType.VOID);
    }

    private IrValue stringPointer(IrString s) {
        IrTemp t = func.newTemp(IrType.pointerTo(IrType.I8));
        emit(IrInstruction.gep(t, s, IrConst.i32(0)));
        return t;
    }

    private IrValue emitRuntimeCall(String name, IrValue arg, IrType retType) {
        IrTemp result = (retType == IrType.VOID) ? null : func.newTemp(retType);
        List<IrValue> args = new ArrayList<>();
        if (arg != null) args.add(arg);
        emit(IrInstruction.call(result, null, name, args, retType));
        return result;
    }

    // ==================== 条件与短路 ====================

    private void genCond(ASTNode node, IrBasicBlock trueB, IrBasicBlock falseB) {
        if (node == null) return;
        String t = node.nodeType;
        if (AstType.COND.equals(t) || AstType.EXP.equals(t)) {
            if (!node.children.isEmpty()) genCond(node.children.get(0), trueB, falseB);
            return;
        }
        if (AstType.L_OR_EXP.equals(t)) {
            if (node.children.size() == 1) {
                genCond(node.children.get(0), trueB, falseB);
                return;
            }
            for (int i = 0; i < node.children.size() - 1; i++) {
                IrBasicBlock mid = newBlock();
                genCond(node.children.get(i), trueB, mid);
                startBlock(mid);
            }
            genCond(node.children.get(node.children.size() - 1), trueB, falseB);
            return;
        }
        if (AstType.L_AND_EXP.equals(t)) {
            if (node.children.size() == 1) {
                genCond(node.children.get(0), trueB, falseB);
                return;
            }
            for (int i = 0; i < node.children.size() - 1; i++) {
                IrBasicBlock mid = newBlock();
                genCond(node.children.get(i), mid, falseB);
                startBlock(mid);
            }
            genCond(node.children.get(node.children.size() - 1), trueB, falseB);
            return;
        }
        if (AstType.UNARY_EXP.equals(t) && !node.children.isEmpty()) {
            ASTNode first = node.children.get(0);
            if (AstType.UNARY_OP.equals(first.nodeType) && first.token != null
                    && TokenType.NOT.equals(first.token.getType()) && node.children.size() > 1) {
                genCond(node.children.get(1), falseB, trueB);
                return;
            }
        }
        IrValue v = genExpr(node);
        emitCondBr(v, trueB, falseB);
    }

    private IrValue genLogicalValue(ASTNode node) {
        boolean isAnd = AstType.L_AND_EXP.equals(node.nodeType);
        if (node.children.size() <= 1) {
            return genExpr(node.children.isEmpty() ? null : node.children.get(0));
        }
        IrLocal res = new IrLocal(func.uniqueName(func.name + ".bool"), IrType.I32);
        emitAlloca(res);

        IrBasicBlock trueB = newBlock();
        IrBasicBlock falseB = newBlock();
        IrBasicBlock endB = newBlock();

        for (int i = 0; i < node.children.size() - 1; i++) {
            IrBasicBlock mid = newBlock();
            if (isAnd) genCond(node.children.get(i), mid, falseB);
            else genCond(node.children.get(i), trueB, mid);
            startBlock(mid);
        }
        genCond(node.children.get(node.children.size() - 1), trueB, falseB);

        startBlock(falseB);
        emitStore(IrConst.i32(0), res, IrType.I32);
        emit(IrInstruction.br(endB));

        startBlock(trueB);
        emitStore(IrConst.i32(1), res, IrType.I32);
        emit(IrInstruction.br(endB));

        startBlock(endB);
        return emitLoad(res, IrType.I32);
    }

    // ==================== 表达式 ====================

    private IrValue genExpr(ASTNode n) {
        if (n == null) return IrConst.i32(0);
        switch (n.nodeType) {
            case AstType.EXP:
            case AstType.CONST_EXP:
            case AstType.COND:
            case AstType.PRIMARY_EXP:
                return n.children.isEmpty() ? IrConst.i32(0) : genExpr(n.children.get(0));
            case AstType.NUMBER:
                return genNumber(n);
            case AstType.L_VAL:
                return genLVal(n);
            case AstType.UNARY_EXP:
                return genUnary(n);
            case AstType.MUL_EXP:
            case AstType.ADD_EXP:
                return genArithChain(n);
            case AstType.REL_EXP:
            case AstType.EQ_EXP:
                return genCompareChain(n);
            case AstType.L_AND_EXP:
            case AstType.L_OR_EXP:
                return genLogicalValue(n);
            default:
                return IrConst.i32(0);
        }
    }

    private IrValue genNumber(ASTNode n) {
        if (n.token == null) return IrConst.i32(0);
        if (TokenType.CHARCON.equals(n.token.getType())) {
            return IrConst.i8(ConstEvaluator.charValue(n.token.getValue()));
        }
        return IrConst.i32(ConstEvaluator.intValue(n.token.getValue()));
    }

    private IrValue genLVal(ASTNode n) {
        Symbol s = n.symbol;
        if (s == null || s.isFunc) return IrConst.i32(0);
        boolean subscript = !n.children.isEmpty();
        IrType elem = elemType(s);
        if (s.isArray) {
            if (!subscript) return arrayBase(s);
            IrValue addr = elementAddr(n, s);
            return emitLoad(addr, elem);
        }
        if (s.isConst) {
            if (s.constValue == null) return IrConst.zero(elem);
            return new IrConst(s.constValue, elem);
        }
        IrValue addr = storageAddr(s);
        if (addr == null) return IrConst.zero(elem);
        return emitLoad(addr, elem);
    }

    /**
     * 数组作为值使用（传参、printf %s）时的首元素指针。
     * 数组对象（alloca/global）先 GEP 到下标 0 退化成元素指针；
     * 数组形参的槽里本来就存着元素指针。
     */
    private IrValue arrayBase(Symbol s) {
        IrType elem = elemType(s);
        IrLocal slot = localSlots.get(s);
        if (arrayParams.contains(s) && slot != null) {
            return emitLoad(slot, IrType.pointerTo(elem));
        }
        IrValue obj = storageAddr(s);
        if (obj == null) return IrConst.i32(0);
        if (obj.type.pointee() != null && obj.type.pointee().isArray()) {
            return arrayElementAddr(obj, IrConst.i32(0), elem);
        }
        return obj;
    }

    private IrValue elementAddr(ASTNode lval, Symbol s) {
        IrType elem = elemType(s);
        IrValue index = genExpr(lval.children.get(0));
        if (!index.type.isInteger()) index = IrConst.i32(0);
        if (index.type == IrType.I8) {
            IrTemp ext = func.newTemp(IrType.I32);
            emit(IrInstruction.cast(IrOp.ZEXT, ext, index));
            index = ext;
        }
        IrValue base;
        if (arrayParams.contains(s)) {
            IrLocal slot = localSlots.get(s);
            base = emitLoad(slot, IrType.pointerTo(elem));
        } else {
            base = storageAddr(s);
        }
        if (base == null) base = IrConst.i32(0);
        return arrayElementAddr(base, index, elem);
    }

    private IrValue genUnary(ASTNode n) {
        if (n.name != null) return genCall(n);          // 函数调用
        if (n.children.isEmpty()) return IrConst.i32(0);
        ASTNode first = n.children.get(0);
        if (AstType.UNARY_OP.equals(first.nodeType)) {
            if (n.children.size() < 2 || first.token == null) return IrConst.i32(0);
            IrValue operand = genExpr(n.children.get(1));
            if (TokenType.NOT.equals(first.token.getType())) {
                return emitIcmp("eq", operand, IrConst.zero(operand.type));
            }
            if (TokenType.MINU.equals(first.token.getType())) {
                return emitBinary("sub", IrConst.zero(operand.type), operand, operand.type);
            }
            return operand;                              // 一元 +
        }
        if (AstType.B_TYPE.equals(first.nodeType)) {     // 显式类型转换
            if (n.children.size() < 2) return IrConst.i32(0);
            IrValue operand = genExpr(n.children.get(1));
            IrType target = irType(first.declType);
            if (target.equals(operand.type)) return operand;
            IrTemp t = func.newTemp(target);
            if (target == IrType.I32 && operand.type == IrType.I8) {
                emit(IrInstruction.cast(IrOp.ZEXT, t, operand));
            } else if (target == IrType.I8 && operand.type == IrType.I32) {
                emit(IrInstruction.cast(IrOp.TRUNC, t, operand));
            } else {
                return operand;
            }
            return t;
        }
        return genExpr(first);                           // PrimaryExp
    }

    private IrValue genArithChain(ASTNode n) {
        if (n.children.isEmpty()) return IrConst.i32(0);
        if (n.children.size() == 1) return genExpr(n.children.get(0));
        IrValue acc = genExpr(n.children.get(0));
        for (int i = 1; i < n.children.size(); i++) {
            IrValue rhs = genExpr(n.children.get(i));
            Token op = (i - 1 < n.opTokens.size()) ? n.opTokens.get(i - 1) : null;
            String opName = arithOpName(op, acc.type);
            if (opName == null) return IrConst.zero(acc.type);
            acc = emitBinary(opName, acc, rhs, acc.type);
        }
        return acc;
    }

    private String arithOpName(Token op, IrType type) {
        if (op == null) return null;
        String t = op.getType();
        boolean isChar = (type == IrType.I8);
        if (TokenType.PLUS.equals(t)) return "add";
        if (TokenType.MINU.equals(t)) return "sub";
        if (TokenType.MULT.equals(t)) return "mul";
        if (TokenType.DIV.equals(t)) return isChar ? "udiv" : "sdiv";
        if (TokenType.MOD.equals(t)) return isChar ? "urem" : "srem";
        return null;
    }

    private IrValue genCompareChain(ASTNode n) {
        if (n.children.isEmpty()) return IrConst.i32(0);
        if (n.children.size() == 1) return genExpr(n.children.get(0));
        IrValue acc = genExpr(n.children.get(0));
        for (int i = 1; i < n.children.size(); i++) {
            IrValue rhs = genExpr(n.children.get(i));
            Token op = (i - 1 < n.opTokens.size()) ? n.opTokens.get(i - 1) : null;
            if (op == null) return IrConst.i32(0);
            // 关系表达式可以连写（如 a < b < c）：第一次比较的结果是 i32 0/1，
            // 若后一个操作数是 char，先零扩展成 i32，保证 IR 两侧类型一致。
            // 对 0/1 与 0..255 的非负值，有符号比较与无符号比较结果相同。
            if (acc.type == IrType.I32 && rhs.type == IrType.I8) {
                rhs = toI32(rhs);
            } else if (acc.type == IrType.I8 && rhs.type == IrType.I32) {
                acc = toI32(acc);
            }
            String pred = comparePredicate(op.getType(), acc.type);
            if (pred == null) return IrConst.i32(0);
            acc = emitIcmp(pred, acc, rhs);
        }
        return acc;
    }

    private IrValue toI32(IrValue v) {
        if (v.type == IrType.I32) return v;
        if (v.type != IrType.I8) return v;
        IrTemp t = func.newTemp(IrType.I32);
        emit(IrInstruction.cast(IrOp.ZEXT, t, v));
        return t;
    }

    private String comparePredicate(String op, IrType operandType) {
        boolean unsigned = (operandType == IrType.I8);
        if (TokenType.EQL.equals(op)) return "eq";
        if (TokenType.NEQ.equals(op)) return "ne";
        if (TokenType.LSS.equals(op)) return unsigned ? "ult" : "slt";
        if (TokenType.GRE.equals(op)) return unsigned ? "ugt" : "sgt";
        if (TokenType.LEQ.equals(op)) return unsigned ? "ule" : "sle";
        if (TokenType.GEQ.equals(op)) return unsigned ? "uge" : "sge";
        return null;
    }

    // ==================== 地址与函数调用 ====================

    private IrValue storageAddr(Symbol s) {
        IrLocal local = localSlots.get(s);
        if (local != null) return local;
        return globalSlots.get(s);
    }

    private IrValue genAddr(ASTNode lval) {
        Symbol s = lval.symbol;
        if (s == null || s.isFunc) return null;
        if (!lval.children.isEmpty()) return elementAddr(lval, s);
        if (s.isArray) return null;                     // 语义错误：数组整体赋值
        return storageAddr(s);
    }

    private IrValue genCall(ASTNode n) {
        List<IrValue> args = new ArrayList<>();
        for (ASTNode c : n.children) {
            if (!AstType.FUNC_R_PARAMS.equals(c.nodeType)) continue;
            for (ASTNode a : c.children) args.add(genExpr(a));
        }
        Symbol s = n.symbol;
        if (s != null && s.isFunc) {
            IrFunction callee = module.function(s.name);
            if (callee == null) return IrConst.i32(0);
            IrType rt = callee.retType;
            IrTemp result = (rt == IrType.VOID) ? null : func.newTemp(rt);
            emit(IrInstruction.call(result, callee, null, args, rt));
            return result != null ? result : IrConst.i32(0);
        }
        String name = n.name;
        IrType rt = runtimeReturnType(name);
        IrTemp result = (rt == IrType.VOID) ? null : func.newTemp(rt);
        emit(IrInstruction.call(result, null, name, args, rt));
        return result != null ? result : IrConst.i32(0);
    }

    private static IrType runtimeReturnType(String name) {
        if ("get_int".equals(name)) return IrType.I32;
        if ("get_char".equals(name)) return IrType.I8;
        if ("get_string".equals(name) || "put_int".equals(name)
                || "put_char".equals(name) || "put_string".equals(name)) return IrType.VOID;
        return IrType.I32;
    }
}
