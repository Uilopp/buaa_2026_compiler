package opt.ir.support;

import ir.model.*;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

// 识别非负初值、单位正步长且由 slt 上界保护的简单归纳变量
public final class InductionAnalysis {
    private final IrFunction function;
    private final DefUseAnalysis defUse;

    public InductionAnalysis(IrFunction function) {
        this.function = function;
        this.defUse = new DefUseAnalysis(function);
    }

    public Set<IrRegister> nonNegative() {
        Set<IrRegister> result = new HashSet<>();
        ControlFlowAnalysis cfg = new ControlFlowAnalysis(function);
        for (ControlFlowAnalysis.Loop loop : cfg.naturalLoops()) {
            IrBasicBlock header = function.basicBlocks().get(loop.header());
            for (IrInstruction instruction : header.instructions()) {
                if (instruction instanceof IrPhi phi && isUnitInduction(phi, header, loop, cfg)) {
                    result.add(phi.result());
                }
            }
        }
        return result;
    }

    private boolean isUnitInduction(IrPhi phi, IrBasicBlock header,
                                    ControlFlowAnalysis.Loop loop, ControlFlowAnalysis cfg) {
        // 只证明单入口、单回边的经典归纳变量。多回边必须逐条证明每个输入；
        // 只要存在一条未证明的路径，就可能把负数误当成非负数。
        Set<Integer> predecessors = new LinkedHashSet<>(cfg.predecessors().get(loop.header()));
        if (predecessors.size() != 2 || phi.operands().size() != 2) {
            return false;
        }
        int external = -1;
        int latch = -1;
        for (int predecessor : predecessors) {
            if (loop.blocks().contains(predecessor)) {
                latch = predecessor;
            } else {
                external = predecessor;
            }
        }
        if (external < 0 || latch < 0 || latch == loop.header()) {
            return false;
        }
        IrValue initial = operandFrom(phi, function.basicBlocks().get(external).label());
        IrValue next = operandFrom(phi, function.basicBlocks().get(latch).label());
        return initial instanceof IrConstant constant && constant.value() >= 0
                && isUnitIncrement(next, phi.result())
                && hasGuardingSignedUpperBound(phi, header, loop);
    }

    private boolean isUnitIncrement(IrValue value, IrRegister induction) {
        if (!(value instanceof IrRegister next)
                || !(defUse.definitionOf(next) instanceof IrBinary increment)
                || increment.opcode() != IrOpcode.ADD) {
            return false;
        }
        return increment.left().equals(induction) && IrConstant.isOne(increment.right())
                || increment.right().equals(induction) && IrConstant.isOne(increment.left());
    }

    private IrValue operandFrom(IrPhi phi, String predecessorLabel) {
        for (IrPhiOperand operand : phi.operands()) {
            if (operand.label().equals(predecessorLabel)) {
                return operand.value();
            }
        }
        return null;
    }

    private boolean hasGuardingSignedUpperBound(IrPhi phi, IrBasicBlock header,
                                                 ControlFlowAnalysis.Loop loop) {
        if (header.instructions().isEmpty()) {
            return false;
        }
        IrInstruction terminator = header.instructions().get(header.instructions().size() - 1);
        if (!(terminator instanceof IrBranch branch)
                || !(branch.condition() instanceof IrRegister condition)) {
            return false;
        }
        IrInstruction definition = defUse.definitionOf(condition);
        if (!(definition instanceof IrCompare compare)
                || compare.predicate() != ComparePredicate.SLT
                || !compare.left().equals(phi.result())
                || header.instructions().stream().noneMatch(instruction -> instruction == definition)) {
            return false;
        }
        int continuing = blockIndex(branch.trueLabel());
        int exiting = blockIndex(branch.falseLabel());
        return continuing >= 0 && loop.blocks().contains(continuing)
                && exiting >= 0 && !loop.blocks().contains(exiting);
    }

    private int blockIndex(String label) {
        for (int i = 0; i < function.basicBlocks().size(); i++) {
            if (function.basicBlocks().get(i).label().equals(label)) {
                return i;
            }
        }
        return -1;
    }
}
