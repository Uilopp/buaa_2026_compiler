package opt.ir.support;

import ir.model.*;

import java.util.HashMap;
import java.util.Map;

// 调用图上的函数内存副作用摘要；递归函数通过单调迭代到达不动点
public final class FunctionModRefAnalysis {
    public enum Effect {
        READ_NONE,
        READ_ONLY,
        READ_WRITE;

        private Effect join(Effect other) {
            return ordinal() >= other.ordinal() ? this : other;
        }
    }

    private final Map<String, Effect> effects;

    public FunctionModRefAnalysis(IrModule module) {
        Map<String, IrFunction> functions = new HashMap<>();
        effects = new HashMap<>();
        for (IrFunction function : module.functions()) {
            functions.put(function.name(), function);
            effects.put(function.name(), Effect.READ_NONE);
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (IrFunction function : module.functions()) {
                Effect effect = summarize(function, functions);
                if (effect != effects.get(function.name())) {
                    effects.put(function.name(), effect);
                    changed = true;
                }
            }
        }
    }

    private Effect summarize(IrFunction function, Map<String, IrFunction> functions) {
        Effect result = Effect.READ_NONE;
        for (IrInstruction instruction : IrTransforms.instructionsOf(function)) {
            if (instruction instanceof IrLoad) {
                result = result.join(Effect.READ_ONLY);
            } else if (instruction instanceof IrStore) {
                result = result.join(Effect.READ_WRITE);
            } else if (instruction instanceof IrCall call) {
                IrFunction callee = functions.get(call.functionName());
                result = result.join(callee == null ? Effect.READ_WRITE
                        : effects.get(call.functionName()));
            }
            if (result == Effect.READ_WRITE) {
                return result;
            }
        }
        return result;
    }

    public Effect effectOf(IrCall call) {
        return effects.getOrDefault(call.functionName(), Effect.READ_WRITE);
    }

    public boolean isReadNone(IrCall call) {
        return effectOf(call) == Effect.READ_NONE;
    }

    public boolean mayWrite(IrCall call) {
        return effectOf(call) == Effect.READ_WRITE;
    }
}
