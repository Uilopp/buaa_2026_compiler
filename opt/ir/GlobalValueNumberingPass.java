package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptFlag;
import opt.ir.support.ControlFlowAnalysis;
import opt.ir.support.FunctionModRefAnalysis;
import opt.ir.support.IrTransforms;
import opt.ir.support.PureExpressions;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// 基于支配树的全局值编号 复用支配点已经计算的纯表达式与纯函数调用
public final class GlobalValueNumberingPass implements IrPass {

    @Override
    public boolean preservesControlFlow(IrModule before, IrModule after, IrPassContext context) {
        return true;
    }
    @Override
    public String name() {
        return "IR 全局值编号";
    }

    @Override
    public IrModule run(IrModule input, IrPassContext context) {
        OptConfig config = context.config();
        FunctionModRefAnalysis modRef = config.enabled(OptFlag.IR_PURE_CALL_OPTIMIZATION)
                ? context.analyses().modRef(input) : null;
        List<IrFunction> functions = new ArrayList<>();
        boolean moduleChanged = false;
        for (IrFunction function : input.functions()) {
            ControlFlowAnalysis cfg = context.analyses().cfg(function);
            List<List<Integer>> children = new ArrayList<>();
            for (int i = 0; i < function.basicBlocks().size(); i++) {
                children.add(new ArrayList<>());
            }
            for (int block : cfg.reachable()) {
                int parent = cfg.immediateDominators().get(block);
                if (parent >= 0) {
                    children.get(parent).add(block);
                }
            }
            List<IrBasicBlock> blocks = new ArrayList<>(function.basicBlocks());
            boolean functionChanged = !blocks.isEmpty()
                    && eliminate(0, children, new HashMap<>(), blocks, modRef);
            if (functionChanged) {
                functions.add(IrTransforms.copyFunction(function, blocks));
                moduleChanged = true;
            } else {
                functions.add(function);
            }
        }
        return moduleChanged ? IrTransforms.copyModule(input, functions) : input;
    }

    private boolean eliminate(int block, List<List<Integer>> children,
                           Map<PureExpressions.Key, IrRegister> inherited,
                           List<IrBasicBlock> blocks, FunctionModRefAnalysis modRef) {
        Map<PureExpressions.Key, IrRegister> available = new HashMap<>(inherited);
        IrBasicBlock source = blocks.get(block);
        List<IrInstruction> instructions = new ArrayList<>();
        boolean changed = false;
        for (IrInstruction instruction : source.instructions()) {
            PureExpressions.Key key = PureExpressions.of(instruction, modRef);
            if (key == null) {
                instructions.add(instruction);
            } else if (available.containsKey(key)) {
                instructions.add(new IrMove(instruction.definition().orElse(null), available.get(key)));
                changed = true;
            } else {
                available.put(key, instruction.definition().orElse(null));
                instructions.add(instruction);
            }
        }
        if (changed) {
            blocks.set(block, IrTransforms.copyBlock(source, instructions));
        }
        for (int child : children.get(block)) {
            changed |= eliminate(child, children, available, blocks, modRef);
        }
        return changed;
    }
}
