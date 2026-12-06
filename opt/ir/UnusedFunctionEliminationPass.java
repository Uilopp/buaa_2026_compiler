package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptPass;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

// 删除内联后不再被调用的函数定义
public final class UnusedFunctionEliminationPass implements OptPass<IrModule> {
    @Override
    public String name() {
        return "IR 未使用函数删除";
    }

    @Override
    public IrModule run(IrModule input, OptConfig config) {
        IrModule result = input;
        while (true) {
            Set<String> called = new HashSet<>();
            for (IrFunction function : result.functions()) {
                for (IrInstruction instruction : IrTransforms.instructionsOf(function)) {
                    if (instruction instanceof IrCall call) {
                        called.add(call.functionName());
                    }
                }
            }
            List<IrFunction> kept = new ArrayList<>();
            for (IrFunction function : result.functions()) {
                if (function.name().equals("main") || called.contains(function.name())) {
                    kept.add(function);
                }
            }
            if (kept.size() == result.functions().size()) {
                return result;
            }
            result = IrTransforms.copyModule(result, kept);
        }
    }
}
