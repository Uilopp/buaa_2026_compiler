package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptFlag;
import opt.OptPass;
import opt.ir.support.AliasAnalysis;
import opt.ir.support.ControlFlowAnalysis;
import opt.ir.support.FunctionModRefAnalysis;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

// 自然循环不变代码外提 每次处理一个循环并重建 CFG
public final class LoopInvariantCodeMotionPass implements OptPass<IrModule, IrPassContext> {
    @Override
    public String name() {
        return "IR 循环不变代码外提";
    }

    @Override
    public IrModule run(IrModule input, IrPassContext context) {
        OptConfig config = context.config();
        FunctionModRefAnalysis modRef = config.enabled(OptFlag.IR_PURE_CALL_OPTIMIZATION)
                ? context.analyses().modRef(input) : null;
        List<IrFunction> functions = new ArrayList<>();
        boolean moduleChanged = false;
        for (IrFunction function : input.functions()) {
            IrFunction next = optimizeFunction(function, modRef);
            moduleChanged |= next != function;
            functions.add(next);
        }
        return moduleChanged ? IrTransforms.copyModule(input, functions) : input;
    }

    private IrFunction optimizeFunction(IrFunction function, FunctionModRefAnalysis modRef) {
        List<IrBasicBlock> blocks = new ArrayList<>(function.basicBlocks());
        int serial = 0;
        boolean functionChanged = false;
        while (true) {
            IrFunction current = IrTransforms.copyFunction(function, blocks);
            ControlFlowAnalysis cfg = new ControlFlowAnalysis(current);
            AliasAnalysis alias = new AliasAnalysis(current);
            boolean changed = false;
            for (ControlFlowAnalysis.Loop loop : cfg.naturalLoops()) {
                String preheaderLabel = "licm" + serial++ + "_preheader";
                changed = hoistLoop(blocks, cfg, loop, preheaderLabel, modRef, alias);
                if (changed) {
                    functionChanged = true;
                    break;
                }
            }
            if (!changed) {
                break;
            }
        }
        return functionChanged ? IrTransforms.copyFunction(function, blocks) : function;
    }

    private boolean hoistLoop(List<IrBasicBlock> blocks, ControlFlowAnalysis cfg,
                              ControlFlowAnalysis.Loop loop, String preheaderLabel,
                              FunctionModRefAnalysis modRef, AliasAnalysis alias) {
        int externalPredecessor = -1;
        int externalCount = 0;
        for (int predecessor : cfg.predecessors().get(loop.header())) {
            if (!loop.blocks().contains(predecessor)) {
                externalPredecessor = predecessor;
                externalCount++;
            }
        }
        // 多个外部入口需要逐边处理，不能用同一个 preheader 合并不同的 Phi 输入
        if (externalCount != 1) {
            return false;
        }

        Set<IrRegister> scalarAllocas = scalarAllocas(blocks);
        Set<IrRegister> definedInLoop = new HashSet<>();
        for (int block : loop.blocks()) {
            for (IrInstruction instruction : blocks.get(block).instructions()) {
                IrRegister result = instruction.definition().orElse(null);
                if (result != null) {
                    definedInLoop.add(result);
                }
            }
        }

        Set<IrRegister> invariant = new HashSet<>();
        Set<IrInstruction> hoisted = new LinkedHashSet<>();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int block : loop.blocks()) {
                for (IrInstruction instruction : blocks.get(block).instructions()) {
                    if (hoisted.contains(instruction) || !safeToHoist(instruction, blocks, loop, scalarAllocas, modRef, alias)) {
                        continue;
                    }
                    if (isInvariant(instruction, definedInLoop, invariant)) {
                        hoisted.add(instruction);
                        invariant.add(instruction.definition().orElse(null));
                        changed = true;
                    }
                }
            }
        }
        if (hoisted.isEmpty()) {
            return false;
        }

        IrBasicBlock preheader = new IrBasicBlock(preheaderLabel);
        for (IrInstruction instruction : orderedHoisted(blocks, loop, hoisted)) {
            preheader.addInstruction(instruction);
        }
        preheader.addInstruction(new IrJump(blocks.get(loop.header()).label()));

        String headerLabel = blocks.get(loop.header()).label();
        String externalLabel = blocks.get(externalPredecessor).label();
        blocks.set(externalPredecessor, redirect(blocks.get(externalPredecessor),
                headerLabel, preheaderLabel));
        for (int block : loop.blocks()) {
            List<IrInstruction> remaining = new ArrayList<>();
            for (IrInstruction instruction : blocks.get(block).instructions()) {
                if (!hoisted.contains(instruction)) {
                    remaining.add(instruction);
                }
            }
            IrBasicBlock updated = IrTransforms.copyBlock(blocks.get(block), remaining);
            if (block == loop.header()) {
                updated = renamePhiPredecessor(updated, externalLabel, preheaderLabel);
            }
            blocks.set(block, updated);
        }
        blocks.add(preheader);
        return true;
    }

    private List<IrInstruction> orderedHoisted(List<IrBasicBlock> blocks,
                                                ControlFlowAnalysis.Loop loop,
                                                Set<IrInstruction> hoisted) {
        Set<IrInstruction> remaining = new HashSet<>(hoisted);
        List<IrInstruction> result = new ArrayList<>();
        while (!remaining.isEmpty()) {
            boolean found = false;
            for (int block : loop.blocks()) {
                for (IrInstruction instruction : blocks.get(block).instructions()) {
                    if (remaining.contains(instruction) && !dependsOnRemaining(instruction, remaining)) {
                        result.add(instruction);
                        remaining.remove(instruction);
                        found = true;
                    }
                }
            }
            if (!found) {
                throw new IllegalStateException("LICM 外提指令存在循环依赖");
            }
        }
        return result;
    }

    private boolean dependsOnRemaining(IrInstruction instruction, Set<IrInstruction> remaining) {
        for (IrValue input : instruction.inputs()) {
            if (!(input instanceof IrRegister register)) {
                continue;
            }
            for (IrInstruction candidate : remaining) {
                if (candidate != instruction && register.equals(candidate.definition().orElse(null))) {
                    return true;
                }
            }
        }
        return false;
    }

    private IrBasicBlock renamePhiPredecessor(IrBasicBlock source, String oldLabel, String newLabel) {
        List<IrInstruction> instructions = new ArrayList<>();
        for (IrInstruction instruction : source.instructions()) {
            if (instruction instanceof IrPhi phi) {
                List<IrPhiOperand> operands = new ArrayList<>();
                for (IrPhiOperand operand : phi.operands()) {
                    operands.add(new IrPhiOperand(
                            operand.label().equals(oldLabel) ? newLabel : operand.label(), operand.value()));
                }
                instructions.add(new IrPhi(phi.result(), operands));
            } else {
                instructions.add(instruction);
            }
        }
        return IrTransforms.copyBlock(source, instructions);
    }

    private boolean safeToHoist(IrInstruction instruction, List<IrBasicBlock> blocks,
                                ControlFlowAnalysis.Loop loop, Set<IrRegister> scalarAllocas,
                                FunctionModRefAnalysis modRef, AliasAnalysis alias) {
        if (instruction instanceof IrCall call) {
            return modRef != null && modRef.isReadNone(call);
        }
        if (instruction instanceof IrLoad load) {
            if (!knownScalarAddress(load.pointer(), scalarAllocas)) {
                return false;
            }
            for (int block : loop.blocks()) {
                for (IrInstruction other : blocks.get(block).instructions()) {
                    if (other instanceof IrCall call && (modRef == null || modRef.mayWrite(call))) {
                        return false;
                    }
                    if (other instanceof IrStore store && alias.mayAlias(store.pointer(), load.pointer())) {
                        return false;
                    }
                }
            }
            return true;
        }
        if (instruction instanceof IrBinary binary) {
            return switch (binary.opcode()) {
                case ADD, SUB, MUL, AND, XOR -> true;
                // 常量非零除数保证外提不会把原本未执行的除零带到零次循环中。
                // -1 单独排除，避免在循环未执行时引入 INT_MIN / -1 的边界求值。
                case SDIV, UDIV, SREM, UREM -> binary.right() instanceof IrConstant constant
                        && constant.value() != 0 && constant.value() != -1;
                default -> false;
            };
        }
        return instruction instanceof IrCompare || instruction instanceof IrCast
                || instruction instanceof IrGep;
    }

    private Set<IrRegister> scalarAllocas(List<IrBasicBlock> blocks) {
        Set<IrRegister> result = new HashSet<>();
        for (IrBasicBlock block : blocks) {
            for (IrInstruction instruction : block.instructions()) {
                if (instruction instanceof IrAlloca alloca && !alloca.allocatedType().isArray()) {
                    result.add(alloca.result());
                }
            }
        }
        return result;
    }

    private boolean knownScalarAddress(IrValue pointer, Set<IrRegister> scalarAllocas) {
        if (pointer instanceof IrGlobalVariable global) {
            return !global.valueType().isArray();
        }
        return pointer instanceof IrRegister register && scalarAllocas.contains(register);
    }

    private boolean isInvariant(IrInstruction instruction, Set<IrRegister> definedInLoop,
                                Set<IrRegister> invariant) {
        final boolean[] result = {true};
        IrTransforms.mapOperands(instruction, value -> {
            if (value instanceof IrRegister register && definedInLoop.contains(register)
                    && !invariant.contains(register)) {
                result[0] = false;
            }
            return value;
        });
        return result[0];
    }

    private IrBasicBlock redirect(IrBasicBlock source, String oldTarget, String newTarget) {
        List<IrInstruction> instructions = new ArrayList<>(source.instructions());
        if (instructions.isEmpty()) {
            return source;
        }
        int index = instructions.size() - 1;
        IrInstruction last = instructions.get(index);
        if (last instanceof IrBranch branch) {
            String trueLabel = branch.trueLabel().equals(oldTarget) ? newTarget : branch.trueLabel();
            String falseLabel = branch.falseLabel().equals(oldTarget) ? newTarget : branch.falseLabel();
            instructions.set(index, new IrBranch(branch.condition(), trueLabel, falseLabel));
        } else if (last instanceof IrJump jump && jump.targetLabel().equals(oldTarget)) {
            instructions.set(index, new IrJump(newTarget));
        }
        return IrTransforms.copyBlock(source, instructions);
    }
}
