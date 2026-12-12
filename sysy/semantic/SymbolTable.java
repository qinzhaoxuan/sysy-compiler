package sysy.semantic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 符号表：按作用域分层的栈式结构。
 *
 * <p>作用域编号（symbol.txt 第一列）的规则：全局作用域是 1，
 * 之后每进入一个作用域（函数体、语句块）就递增分配一个新编号，退出时不回收。
 * 同一个作用域里的符号共享一个编号，编号小的先输出。
 *
 * <p>可见性：{@link #lookup} 由内向外逐层查找（内层同名符号遮蔽外层），
 * {@link #lookupLocal} 只看当前作用域——名字重定义（b 类错误）用它判断。
 */
public class SymbolTable {

    private final List<Map<String, Symbol>> scopes = new ArrayList<>();   // 各层：name -> Symbol
    private final List<Integer> scopeIds = new ArrayList<>();             // 各层的对外编号
    private final List<Symbol> allSymbols = new ArrayList<>();            // 按声明顺序记录
    private int nextScopeId = 1;

    public SymbolTable() {
        scopes.add(new HashMap<>());
        scopeIds.add(1);          // 全局作用域编号 = 1
    }

    /** 进入新作用域（函数体、语句块），返回其编号。 */
    public int enterScope() {
        scopes.add(new HashMap<>());
        nextScopeId++;
        scopeIds.add(nextScopeId);
        return nextScopeId;
    }

    /** 退出当前作用域（该作用域内的符号随之不可见）。 */
    public void exitScope() {
        scopes.remove(scopes.size() - 1);
        scopeIds.remove(scopeIds.size() - 1);
    }

    public int currentScopeId() {
        return scopeIds.get(scopeIds.size() - 1);
    }

    /** 只在当前作用域里查（用于 b 类错误：同一作用域内不能重名）。 */
    public Symbol lookupLocal(String name) {
        return scopes.get(scopes.size() - 1).get(name);
    }

    /** 由内向外逐层查，返回最近的同名声明的符号；找不到返回 null（c 类错误）。 */
    public Symbol lookup(String name) {
        for (int i = scopes.size() - 1; i >= 0; i--) {
            Symbol s = scopes.get(i).get(name);
            if (s != null) return s;
        }
        return null;
    }

    /**
     * 插入当前作用域。若该作用域已有同名符号则返回 false（调用方据此报 b）。
     * 插入时用当前作用域编号覆盖 s.scopeId。
     */
    public boolean insert(Symbol s) {
        Map<String, Symbol> cur = scopes.get(scopes.size() - 1);
        if (cur.containsKey(s.name)) return false;
        s.scopeId = scopeIds.get(scopeIds.size() - 1);
        cur.put(s.name, s);
        allSymbols.add(s);
        return true;
    }

    public List<Symbol> getAllSymbols() {
        return allSymbols;
    }

    /** 按作用域编号稳定排序（同一作用域内保持声明顺序），供 symbol.txt 输出。 */
    public List<Symbol> getSortedSymbols() {
        List<Symbol> sorted = new ArrayList<>(allSymbols);
        sorted.sort((a, b) -> {
            if (a.scopeId != b.scopeId) return Integer.compare(a.scopeId, b.scopeId);
            return 0;
        });
        return sorted;
    }
}
