package opt.ir.support;

import ir.model.IrFunction;
import ir.model.IrModule;

import java.util.IdentityHashMap;
import java.util.Map;

// 以不可变对象身份为键缓存分析；任何 Pass 执行后统一失效
public final class AnalysisManager {
    private final Map<IrFunction, ControlFlowAnalysis> controlFlows = new IdentityHashMap<>();
    private final Map<IrFunction, DefUseAnalysis> defUses = new IdentityHashMap<>();
    private final Map<IrModule, FunctionModRefAnalysis> modRefs = new IdentityHashMap<>();

    public ControlFlowAnalysis cfg(IrFunction function) {
        return controlFlows.computeIfAbsent(function, ControlFlowAnalysis::new);
    }

    public DefUseAnalysis defUse(IrFunction function) {
        return defUses.computeIfAbsent(function, DefUseAnalysis::new);
    }

    public FunctionModRefAnalysis modRef(IrModule module) {
        return modRefs.computeIfAbsent(module, FunctionModRefAnalysis::new);
    }

    public void invalidate() {
        controlFlows.clear();
        defUses.clear();
        modRefs.clear();
    }
}
