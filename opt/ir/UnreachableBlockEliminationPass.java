package opt.ir;

import ir.model.*;
import opt.OptPass;
import opt.ir.support.IrTransforms;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 从入口基本块做可达性分析 删除不可达代码
public final class UnreachableBlockEliminationPass implements OptPass<IrModule, IrPassContext> {
    @Override
    public String name() {
        return "IR 不可达块删除";
    }

    @Override
    public IrModule run(IrModule input, IrPassContext context) {
        List<IrFunction> functions = new ArrayList<>();
        boolean moduleChanged = false;
        for (IrFunction function : input.functions()) {
            Map<String, IrBasicBlock> blocks = new HashMap<>();
            for (IrBasicBlock block : function.basicBlocks()) {
                blocks.put(block.label(), block);
            }
            Set<String> reachable = new HashSet<>();
            Deque<String> work = new ArrayDeque<>();
            if (!function.basicBlocks().isEmpty()) {
                work.add(function.basicBlocks().get(0).label());
            }
            while (!work.isEmpty()) {
                String label = work.remove();
                if (!reachable.add(label)) {
                    continue;
                }
                IrBasicBlock block = blocks.get(label);
                if (block.instructions().isEmpty()) {
                    continue;
                }
                IrInstruction last = block.instructions().get(block.instructions().size() - 1);
                if (last instanceof IrBranch branch) {
                    work.add(branch.trueLabel());
                    work.add(branch.falseLabel());
                } else if (last instanceof IrJump jump) {
                    work.add(jump.targetLabel());
                }
            }
            List<IrBasicBlock> kept = new ArrayList<>();
            for (IrBasicBlock block : function.basicBlocks()) {
                if (reachable.contains(block.label())) {
                    kept.add(block);
                }
            }
            if (kept.size() == function.basicBlocks().size()) {
                functions.add(function);
            } else {
                functions.add(IrTransforms.repairPhiPredecessors(
                        IrTransforms.copyFunction(function, kept)));
                moduleChanged = true;
            }
        }
        return moduleChanged ? IrTransforms.copyModule(input, functions) : input;
    }
}
