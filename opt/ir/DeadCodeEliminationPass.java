package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptFlag;
import opt.ir.support.DefUseAnalysis;
import opt.ir.support.FunctionModRefAnalysis;
import opt.ir.support.IrTransforms;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

// 基于 Def-Use 索引，从副作用指令反向标记活跃定义
public final class DeadCodeEliminationPass implements IrPass {

    @Override
    public boolean preservesControlFlow(IrModule before, IrModule after, IrPassContext context) {
        return true;
    }
    @Override
    public String name() {
        return "IR 死代码删除";
    }

    @Override
    public IrModule run(IrModule input, IrPassContext context) {
        OptConfig config = context.config();
        FunctionModRefAnalysis modRef = config.enabled(OptFlag.IR_PURE_CALL_OPTIMIZATION)
                ? context.analyses().modRef(input) : null;
        List<IrFunction> functions = new ArrayList<>();
        boolean moduleChanged = false;
        for (IrFunction function : input.functions()) {
            DefUseAnalysis analysis = context.analyses().defUse(function);
            Set<IrRegister> used = new HashSet<>();
            Deque<IrRegister> work = new ArrayDeque<>();
            for (IrInstruction instruction : IrTransforms.instructionsOf(function)) {
                if (hasSideEffects(instruction, modRef)) {
                    collectInputs(instruction, used, work);
                }
            }
            while (!work.isEmpty()) {
                IrInstruction definition = analysis.definitionOf(work.remove());
                if (definition != null) {
                    collectInputs(definition, used, work);
                }
            }

            List<IrBasicBlock> blocks = new ArrayList<>();
            boolean functionChanged = false;
            for (IrBasicBlock block : function.basicBlocks()) {
                List<IrInstruction> kept = new ArrayList<>();
                for (IrInstruction instruction : block.instructions()) {
                    IrRegister result = instruction.definition().orElse(null);
                    if (hasSideEffects(instruction, modRef) || result == null || used.contains(result)) {
                        kept.add(instruction);
                    }
                }
                if (kept.size() != block.instructions().size()) {
                    blocks.add(IrTransforms.copyBlock(block, kept));
                    functionChanged = true;
                } else {
                    blocks.add(block);
                }
            }
            if (functionChanged) {
                functions.add(IrTransforms.copyFunction(function, blocks));
                moduleChanged = true;
            } else {
                functions.add(function);
            }
        }
        return moduleChanged ? IrTransforms.copyModule(input, functions) : input;
    }

    private boolean hasSideEffects(IrInstruction instruction, FunctionModRefAnalysis modRef) {
        return instruction.hasSideEffects()
                && (!(instruction instanceof IrCall call) || modRef == null || !modRef.isReadNone(call));
    }

    private void collectInputs(IrInstruction instruction, Set<IrRegister> used,
                               Deque<IrRegister> work) {
        for (IrValue input : instruction.inputs()) {
            if (input instanceof IrRegister register && used.add(register)) {
                work.add(register);
            }
        }
    }
}
