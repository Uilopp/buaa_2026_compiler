package opt.ir.support;

import ir.model.*;

import java.util.HashSet;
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
                if (instruction instanceof IrPhi phi && isUnitInduction(phi, header, loop)) {
                    result.add(phi.result());
                }
            }
        }
        return result;
    }

    private boolean isUnitInduction(IrPhi phi, IrBasicBlock header, ControlFlowAnalysis.Loop loop) {
        boolean nonNegativeInitial = false;
        boolean unitIncrement = false;
        for (IrPhiOperand operand : phi.operands()) {
            int predecessor = blockOfLabel(operand.label());
            if (predecessor < 0) {
                continue;
            }
            if (!loop.blocks().contains(predecessor)) {
                nonNegativeInitial |= operand.value() instanceof IrConstant constant && constant.value() >= 0;
                continue;
            }
            if (operand.value() instanceof IrRegister next
                    && defUse.definitionOf(next) instanceof IrBinary increment
                    && increment.opcode().equals("add")
                    && ((increment.left().equals(phi.result()) && isOne(increment.right()))
                    || (increment.right().equals(phi.result()) && isOne(increment.left())))) {
                unitIncrement = true;
            }
        }
        return nonNegativeInitial && unitIncrement && hasSignedUpperBound(phi, header);
    }

    private boolean hasSignedUpperBound(IrPhi phi, IrBasicBlock header) {
        for (IrInstruction instruction : header.instructions()) {
            if (!(instruction instanceof IrBranch branch)) {
                continue;
            }
            if (branch.condition() instanceof IrRegister condition
                    && defUse.definitionOf(condition) instanceof IrCompare compare
                    && compare.predicate().equals("slt") && compare.left().equals(phi.result())) {
                return true;
            }
        }
        return false;
    }

    private int blockOfLabel(String label) {
        for (int i = 0; i < function.basicBlocks().size(); i++) {
            if (function.basicBlocks().get(i).label().equals(label)) {
                return i;
            }
        }
        return -1;
    }

    private boolean isOne(IrValue value) {
        return value instanceof IrConstant constant && constant.value() == 1;
    }
}
