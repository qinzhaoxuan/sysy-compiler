package sysy.opt;

import sysy.ir.IrModule;

import java.util.ArrayList;
import java.util.List;

/**
 * 优化驱动：按优化级别组装 pass。
 *
 * <p>当前提供：
 * <ul>
 *   <li>O0（默认）：不优化，保证与前端语义完全一致；</li>
 *   <li>O1：局部常量折叠；</li>
 *   <li>O2：与 O1 相同（后续扩展点）。</li>
 * </ul>
 * 每个 pass 都实现 {@link IrPass}，方便单独开启/关闭与差分测试。
 */
public final class Optimizer {

    private Optimizer() {
    }

    public static void optimize(IrModule module, int level) {
        if (level <= 0) return;
        List<IrPass> passes = new ArrayList<>();
        passes.add(new ConstantFoldingPass());
        // 扩展点：后续在这里按 level 加入死代码删除、mem2reg、循环优化……
        for (IrPass p : passes) {
            p.run(module);
        }
    }
}
