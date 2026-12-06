package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptPass;
import opt.ir.support.DefUseAnalysis;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.List;

// 组合局部恒等式、布尔转换和代数化简，为 GVN 与分支选择提供规范 IR
public final class InstCombinePass implements OptPass<IrModule> {
    @Override
    public String name() {
        return "IR 指令组合与代数化简";
    }

    @Override
    public IrModule run(IrModule input, OptConfig config) {
        List<IrFunction> functions = new ArrayList<>();
        for (IrFunction function : input.functions()) {
            DefUseAnalysis defUse = config.analyses().defUse(function);
            List<IrBasicBlock> blocks = new ArrayList<>();
            for (IrBasicBlock block : function.basicBlocks()) {
                List<IrInstruction> instructions = new ArrayList<>();
                for (IrInstruction instruction : block.instructions()) {
                    instructions.add(simplify(instruction, defUse));
                }
                blocks.add(IrTransforms.copyBlock(block, instructions));
            }
            functions.add(IrTransforms.copyFunction(function, blocks));
        }
        return IrTransforms.copyModule(input, functions);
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
        String op = binary.opcode();
        IrValue left = binary.left();
        IrValue right = binary.right();
        IrBinary leftBinary = definingBinary(left, defUse);
        IrBinary rightBinary = definingBinary(right, defUse);
        if ((op.equals("shl") || op.equals("lshr") || op.equals("ashr")) && isConstant(right, 0)) {
            return new IrMove(binary.result(), left);
        }
        if (op.equals("and")) {
            if (isConstant(left, 0) || isConstant(right, 0)) {
                return new IrMove(binary.result(), zero(binary.result().type()));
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
        if (op.equals("sub") && isConstant(left, 0) && rightBinary != null
                && rightBinary.opcode().equals("sub") && isConstant(rightBinary.left(), 0)) {
            return new IrMove(binary.result(), rightBinary.right());
        }
        if (op.equals("sub") && leftBinary != null && leftBinary.opcode().equals("add")) {
            if (leftBinary.left().equals(right)) {
                return new IrMove(binary.result(), leftBinary.right());
            }
            if (leftBinary.right().equals(right)) {
                return new IrMove(binary.result(), leftBinary.left());
            }
        }
        if (op.equals("add") && rightBinary != null && rightBinary.opcode().equals("sub")
                && rightBinary.right().equals(left)) {
            return new IrMove(binary.result(), rightBinary.left());
        }
        if (right instanceof IrConstant outer && leftBinary != null
                && leftBinary.right() instanceof IrConstant previous
                && (op.equals("add") || op.equals("sub"))
                && (leftBinary.opcode().equals("add") || leftBinary.opcode().equals("sub"))) {
            int delta = leftBinary.opcode().equals("add") ? previous.value() : -previous.value();
            int adjustment = op.equals("add") ? outer.value() : -outer.value();
            int combined = delta + adjustment;
            if (combined == 0) {
                return new IrMove(binary.result(), leftBinary.left());
            }
            return new IrBinary(binary.result(), "add", leftBinary.left(),
                    new IrConstant(binary.result().type(), combined));
        }
        return null;
    }

    private IrInstruction simplifyCompare(IrCompare compare, DefUseAnalysis defUse) {
        if (compare.left().equals(compare.right())) {
            boolean value = switch (compare.predicate()) {
                case "eq", "sle", "sge", "ule", "uge" -> true;
                case "ne", "slt", "sgt", "ult", "ugt" -> false;
                default -> throw new IllegalArgumentException("未知比较 " + compare.predicate());
            };
            return new IrMove(compare.result(), new IrConstant(IrType.I1, value ? 1 : 0));
        }
        if (!compare.predicate().equals("eq") && !compare.predicate().equals("ne")) {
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
        if (cast == null || !cast.opcode().equals("zext")
                || cast.value().type() != IrType.I1 || cast.targetType() != IrType.I32
                || !(constantCandidate instanceof IrConstant constant)
                || (constant.value() != 0 && constant.value() != 1)) {
            return null;
        }
        boolean equal = compare.predicate().equals("eq");
        boolean sameAsCast = equal == (constant.value() == 1);
        if (sameAsCast) {
            return new IrMove(compare.result(), cast.value());
        }
        return new IrCompare(compare.result(), "eq", cast.value(), zero(IrType.I1));
    }

    private IrBinary definingBinary(IrValue value, DefUseAnalysis defUse) {
        return value instanceof IrRegister register
                && defUse.definitionOf(register) instanceof IrBinary binary ? binary : null;
    }

    private boolean isConstant(IrValue value, int expected) {
        return value instanceof IrConstant constant && constant.value() == expected;
    }

    private IrConstant zero(IrType type) {
        return new IrConstant(type, 0);
    }
}
