package sysy.opt;

import sysy.ir.IrModule;

/**
 * 中间代码优化 pass 的统一接口。
 *
 * <p>后续新增优化（常量传播、死代码删除、mem2reg、循环优化……）只需实现本接口，
 * 在 {@link Optimizer} 里按优化级别注册；每个 pass 都可以单独开关。
 */
public interface IrPass {

    /** pass 名称（用于日志/调试输出）。 */
    String name();

    /** 原地修改模块。必须在 IR 不变量下工作。 */
    void run(IrModule module);
}
