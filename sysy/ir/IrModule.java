package sysy.ir;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 一个编译单元的中间代码：全局对象、字符串池、函数。 */
public final class IrModule {

    public final List<IrGlobal> globals = new ArrayList<>();
    public final List<IrString> strings = new ArrayList<>();
    public final List<IrFunction> functions = new ArrayList<>();
    public final Map<String, IrFunction> functionByName = new LinkedHashMap<>();

    private final Map<String, IrString> stringPool = new LinkedHashMap<>();
    private final Map<String, IrGlobal> globalByName = new LinkedHashMap<>();

    public void addGlobal(IrGlobal g) {
        globals.add(g);
        globalByName.put(g.name, g);
    }

    public IrGlobal global(String name) { return globalByName.get(name); }

    public void addFunction(IrFunction f) {
        functions.add(f);
        functionByName.put(f.name, f);
    }

    public IrFunction function(String name) { return functionByName.get(name); }

    /**
     * 按内容去重地登记字符串常量。
     *
     * @param content 不含结尾 0 的原始字节（格式串文本段 / 字符串常量）
     */
    public IrString internString(byte[] content) {
        byte[] bytes = Arrays.copyOf(content, content.length + 1);   // 末尾补 0
        String key = Arrays.toString(bytes);
        IrString s = stringPool.get(key);
        if (s != null) return s;
        s = new IrString(".str" + strings.size(), bytes);
        strings.add(s);
        stringPool.put(key, s);
        return s;
    }
}
