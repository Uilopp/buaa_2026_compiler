package opt.ir;

import ir.model.IrModule;
import opt.OptPass;

// IR Pass 可声明其变换是否保持每个同名函数的控制流图不变。
public interface IrPass extends OptPass<IrModule, IrPassContext> {
    default boolean preservesControlFlow(IrModule before, IrModule after, IrPassContext context) {
        return false;
    }
}
