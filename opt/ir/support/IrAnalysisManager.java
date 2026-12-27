package opt.ir.support;

import ir.model.IrFunction;
import ir.model.IrModule;

import java.util.IdentityHashMap;
import java.util.Map;

// 以不可变 IR 对象身份为键缓存分析。Pass 必须替换被修改的对象，不能原地改写。
public final class IrAnalysisManager {
    private final Map<IrFunction, ControlFlowAnalysis> controlFlows = new IdentityHashMap<>();
    private final Map<IrFunction, DefUseAnalysis> defUses = new IdentityHashMap<>();
    private final Map<IrModule, FunctionModRefAnalysis> modRefs = new IdentityHashMap<>();

    public ControlFlowAnalysis cfg(IrFunction function) {
        return controlFlows.computeIfAbsent(function, ControlFlowAnalysis::new);
    }

    public DefUseAnalysis defUse(IrFunction function) {
        return defUses.computeIfAbsent(function, DefUseAnalysis::new);
    }

    // 仅当 Pass 声明保持 CFG，且新旧函数具有相同块序与边时调用。
    public void carryControlFlow(IrFunction from, IrFunction to) {
        ControlFlowAnalysis analysis = controlFlows.get(from);
        if (analysis != null) {
            controlFlows.put(to, analysis);
        }
    }

    public FunctionModRefAnalysis modRef(IrModule module) {
        return modRefs.computeIfAbsent(module, FunctionModRefAnalysis::new);
    }
}
