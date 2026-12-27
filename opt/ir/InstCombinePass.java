package opt.ir;

import ir.model.*;
import opt.ir.support.DefUseAnalysis;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.List;

// 组合局部恒等式、布尔转换和代数化简，为 GVN 与分支选择提供规范 IR
public final class InstCombinePass implements IrPass {

    @Override
    public boolean preservesControlFlow(IrModule before, IrModule after, IrPassContext context) {
        return true;
    }
    @Override
    public String name() {
        return "IR 指令组合与代数化简";
    }

    @Override
    public IrModule run(IrModule input, IrPassContext context) {
        List<IrFunction> functions = new ArrayList<>();
        boolean moduleChanged = false;
        for (IrFunction function : input.functions()) {
            DefUseAnalysis defUse = context.analyses().defUse(function);
            List<IrBasicBlock> blocks = new ArrayList<>();
            boolean functionChanged = false;
            for (IrBasicBlock block : function.basicBlocks()) {
                List<IrInstruction> instructions = new ArrayList<>();
                boolean blockChanged = false;
                for (IrInstruction instruction : block.instructions()) {
                    IrInstruction simplified = simplify(instruction, defUse);
                    blockChanged |= simplified != instruction;
                    instructions.add(simplified);
                }
                if (blockChanged) {
                    blocks.add(IrTransforms.copyBlock(block, instructions));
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

    private IrInstruction simplify(IrInstruction instruction, DefUseAnalysis defUse) {
        if (instruction instanceof IrBinary binary) {
            IrInstruction simplified = simplifyBinary(binary, defUse);
            if (simplified != null) {
                return simplified;
            }
        }
        if (instruction instanceof IrCompare compare) {
            IrInstruction simplified = simplifyCompare(compare, defUse);
            if (simplified != null) {
                return simplified;
            }
        }
        if (instruction instanceof IrPhi phi) {
            IrValue replacement = null;
            for (IrPhiOperand operand : phi.operands()) {
                if (operand.value().equals(phi.result())) {
                    continue;
                }
                if (replacement == null) {
                    replacement = operand.value();
                } else if (!replacement.equals(operand.value())) {
                    return phi;
                }
            }
            if (replacement != null) {
                return new IrMove(phi.result(), replacement);
            }
        }
        return instruction;
    }

    private IrInstruction simplifyBinary(IrBinary binary, DefUseAnalysis defUse) {
        IrOpcode op = binary.opcode();
        IrValue left = binary.left();
        IrValue right = binary.right();
        IrBinary leftBinary = definingBinary(left, defUse);
        IrBinary rightBinary = definingBinary(right, defUse);
        if ((op == IrOpcode.SHL || op == IrOpcode.LSHR || op == IrOpcode.ASHR) && isConstant(right, 0)) {
            return new IrMove(binary.result(), left);
        }
        if (op == IrOpcode.AND) {
            if (isConstant(left, 0) || isConstant(right, 0)) {
                return new IrMove(binary.result(), IrConstant.zero(binary.result().type()));
            }
            if (isConstant(right, -1)) {
                return new IrMove(binary.result(), left);
            }
            if (isConstant(left, -1)) {
                return new IrMove(binary.result(), right);
            }
            if (left.equals(right)) {
                return new IrMove(binary.result(), left);
            }
        }
        if (op == IrOpcode.SUB && isConstant(left, 0) && rightBinary != null
                && rightBinary.opcode() == IrOpcode.SUB && isConstant(rightBinary.left(), 0)) {
            return new IrMove(binary.result(), rightBinary.right());
        }
        if (op == IrOpcode.SUB && leftBinary != null && leftBinary.opcode() == IrOpcode.ADD) {
            if (leftBinary.left().equals(right)) {
                return new IrMove(binary.result(), leftBinary.right());
            }
            if (leftBinary.right().equals(right)) {
                return new IrMove(binary.result(), leftBinary.left());
            }
        }
        if (op == IrOpcode.ADD && rightBinary != null && rightBinary.opcode() == IrOpcode.SUB
                && rightBinary.right().equals(left)) {
            return new IrMove(binary.result(), rightBinary.left());
        }
        if (right instanceof IrConstant outer && leftBinary != null
                && leftBinary.right() instanceof IrConstant previous
                && (op == IrOpcode.ADD || op == IrOpcode.SUB)
                && (leftBinary.opcode() == IrOpcode.ADD || leftBinary.opcode() == IrOpcode.SUB)) {
            int delta = leftBinary.opcode() == IrOpcode.ADD ? previous.value() : -previous.value();
            int adjustment = op == IrOpcode.ADD ? outer.value() : -outer.value();
            int combined = delta + adjustment;
            if (combined == 0) {
                return new IrMove(binary.result(), leftBinary.left());
            }
            return new IrBinary(binary.result(), IrOpcode.ADD, leftBinary.left(),
                    new IrConstant(binary.result().type(), combined));
        }
        return null;
    }

    private IrInstruction simplifyCompare(IrCompare compare, DefUseAnalysis defUse) {
        if (compare.left().equals(compare.right())) {
            boolean value = switch (compare.predicate()) {
                case EQ, SLE, SGE, ULE, UGE -> true;
                case NE, SLT, SGT, ULT, UGT -> false;
            };
            return new IrMove(compare.result(), new IrConstant(IrType.I1, value ? 1 : 0));
        }
        if (compare.predicate() != ComparePredicate.EQ && compare.predicate() != ComparePredicate.NE) {
            return null;
        }
        IrInstruction direct = booleanCastCompare(compare, compare.left(), compare.right(), defUse);
        if (direct != null) {
            return direct;
        }
        return booleanCastCompare(compare, compare.right(), compare.left(), defUse);
    }

    private IrInstruction booleanCastCompare(IrCompare compare, IrValue castCandidate,
                                              IrValue constantCandidate, DefUseAnalysis defUse) {
        IrCast cast = castCandidate instanceof IrRegister register
                && defUse.definitionOf(register) instanceof IrCast definition ? definition : null;
        if (cast == null || cast.opcode() != CastOpcode.ZEXT
                || cast.value().type() != IrType.I1 || cast.targetType() != IrType.I32
                || !(constantCandidate instanceof IrConstant constant)
                || (constant.value() != 0 && constant.value() != 1)) {
            return null;
        }
        boolean equal = compare.predicate() == ComparePredicate.EQ;
        boolean sameAsCast = equal == (constant.value() == 1);
        if (sameAsCast) {
            return new IrMove(compare.result(), cast.value());
        }
        return new IrCompare(compare.result(), ComparePredicate.EQ, cast.value(), IrConstant.zero(IrType.I1));
    }

    private IrBinary definingBinary(IrValue value, DefUseAnalysis defUse) {
        return value instanceof IrRegister register
                && defUse.definitionOf(register) instanceof IrBinary binary ? binary : null;
    }

    private boolean isConstant(IrValue value, int expected) {
        return value instanceof IrConstant constant && constant.value() == expected;
    }

}
