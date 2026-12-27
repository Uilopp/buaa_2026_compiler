package opt.ir;

import ir.model.IrFunction;
import ir.model.IrModule;
import opt.OptPass;
import opt.PassObserver;

import java.util.HashMap;
import java.util.Map;

// 在替换函数对象后，把仍然有效的 CFG 分析迁移到新对象。
public enum IrPassObserver implements PassObserver<IrModule, IrPassContext> {
    INSTANCE;

    @Override
    public void afterPass(OptPass<IrModule, IrPassContext> pass,
                          IrModule before, IrModule after, IrPassContext context) {
        if (before == after || !(pass instanceof IrPass irPass)
                || !irPass.preservesControlFlow(before, after, context)) {
            return;
        }
        Map<String, IrFunction> replacements = new HashMap<>();
        for (IrFunction function : after.functions()) {
            replacements.put(function.name(), function);
        }
        for (IrFunction function : before.functions()) {
            IrFunction replacement = replacements.get(function.name());
            if (replacement != null && replacement != function) {
                context.analyses().carryControlFlow(function, replacement);
            }
        }
    }
}
