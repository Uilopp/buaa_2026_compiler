package opt.ir;

import ir.model.*;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.List;

// 常量折叠 代数恒等式和零偏移地址计算
// 唯一会改写 CFG 的指令级 pass（分支常量化成跳转），因此用 moduleChanged/cfgChanged
// 决定是否重建并修复 Phi 前驱；未变化时原样返回输入对象。
public final class ConstantFoldingPass implements IrPass {
    @Override
    public String name() {
        return "IR 常量折叠";
    }

    @Override
    public IrModule run(IrModule input, IrPassContext context) {
        List<IrFunction> functions = new ArrayList<>();
        boolean moduleChanged = false;
        for (IrFunction function : input.functions()) {
            List<IrBasicBlock> blocks = new ArrayList<>();
            boolean functionChanged = false;
            boolean cfgChanged = false;
            for (IrBasicBlock block : function.basicBlocks()) {
                List<IrInstruction> instructions = new ArrayList<>();
                for (IrInstruction instruction : block.instructions()) {
                    IrInstruction folded = fold(instruction);
                    functionChanged |= !folded.equals(instruction);
                    cfgChanged |= instruction instanceof IrBranch && folded instanceof IrJump;
                    instructions.add(folded);
                }
                blocks.add(IrTransforms.copyBlock(block, instructions));
            }
            if (!functionChanged) {
                functions.add(function);
                continue;
            }
            moduleChanged = true;
            IrFunction transformed = IrTransforms.copyFunction(function, blocks);
            functions.add(cfgChanged ? IrTransforms.repairPhiPredecessors(transformed) : transformed);
        }
        return moduleChanged ? IrTransforms.copyModule(input, functions) : input;
    }

    @Override
    public boolean preservesControlFlow(IrModule before, IrModule after, IrPassContext context) {
        return IrTransforms.sameControlFlow(before, after);
    }

    private IrInstruction fold(IrInstruction instruction) {
        if (instruction instanceof IrBinary binary) {
            if (binary.left() instanceof IrConstant left
                    && binary.right() instanceof IrConstant right) {
                Integer value = evaluate(binary.opcode(), left, right);
                if (value != null) {
                    return new IrMove(binary.result(),
                            new IrConstant(binary.result().type(), value));
                }
            }
            if (binary.opcode() == IrOpcode.ADD) {
                if (IrConstant.isZero(binary.left())) {
                    return new IrMove(binary.result(), binary.right());
                }
                if (IrConstant.isZero(binary.right())) {
                    return new IrMove(binary.result(), binary.left());
                }
            }
            if (binary.opcode() == IrOpcode.SUB) {
                if (IrConstant.isZero(binary.right())) {
                    return new IrMove(binary.result(), binary.left());
                }
                if (binary.left().equals(binary.right())) {
                    return new IrMove(binary.result(), IrConstant.zero(binary.result().type()));
                }
            }
            if (binary.opcode() == IrOpcode.MUL) {
                if (IrConstant.isZero(binary.left()) || IrConstant.isZero(binary.right())) {
                    return new IrMove(binary.result(), IrConstant.zero(binary.result().type()));
                }
                if (IrConstant.isOne(binary.left())) {
                    return new IrMove(binary.result(), binary.right());
                }
                if (IrConstant.isOne(binary.right())) {
                    return new IrMove(binary.result(), binary.left());
                }
            }
            if ((binary.opcode() == IrOpcode.SDIV || binary.opcode() == IrOpcode.UDIV)
                    && IrConstant.isOne(binary.right())) {
                return new IrMove(binary.result(), binary.left());
            }
            if ((binary.opcode() == IrOpcode.SREM || binary.opcode() == IrOpcode.UREM)
                    && IrConstant.isOne(binary.right())) {
                return new IrMove(binary.result(), IrConstant.zero(binary.result().type()));
            }
        }
        if (instruction instanceof IrCompare compare
                && compare.left() instanceof IrConstant left
                && compare.right() instanceof IrConstant right) {
            int a = left.value();
            int b = right.value();
            boolean value = switch (compare.predicate()) {
                case EQ -> a == b;
                case NE -> a != b;
                case SLT -> a < b;
                case SGT -> a > b;
                case SLE -> a <= b;
                case SGE -> a >= b;
                case ULT -> Integer.compareUnsigned(a, b) < 0;
                case UGT -> Integer.compareUnsigned(a, b) > 0;
                case ULE -> Integer.compareUnsigned(a, b) <= 0;
                case UGE -> Integer.compareUnsigned(a, b) >= 0;
            };
            return new IrMove(compare.result(), new IrConstant(IrType.I1, value ? 1 : 0));
        }
        if (instruction instanceof IrCast cast && cast.value() instanceof IrConstant constant) {
            return new IrMove(cast.result(), new IrConstant(cast.targetType(), constant.value()));
        }
        if (instruction instanceof IrGep gep && gep.indices().stream().allMatch(IrConstant::isZero)
                && !gep.pointer().type().equals(gep.result().type())) {
            return new IrCast(gep.result(), CastOpcode.BITCAST, gep.pointer(), gep.result().type());
        }
        if (instruction instanceof IrBranch branch
                && branch.condition() instanceof IrConstant condition) {
            return new IrJump(condition.value() != 0 ? branch.trueLabel() : branch.falseLabel());
        }
        return instruction;
    }

    private Integer evaluate(IrOpcode opcode, IrConstant left, IrConstant right) {
        int a = left.value();
        int b = right.value();
        if ((opcode == IrOpcode.SDIV || opcode == IrOpcode.UDIV
                || opcode == IrOpcode.SREM || opcode == IrOpcode.UREM) && b == 0) {
            return null;
        }
        return switch (opcode) {
            case ADD -> a + b;
            case SUB -> a - b;
            case MUL -> a * b;
            case SDIV -> a == Integer.MIN_VALUE && b == -1 ? Integer.MIN_VALUE : a / b;
            case UDIV -> Integer.divideUnsigned(a, b);
            case SREM -> a == Integer.MIN_VALUE && b == -1 ? 0 : a % b;
            case UREM -> Integer.remainderUnsigned(a, b);
            case SHL -> a << b;
            case ASHR -> a >> b;
            case LSHR -> a >>> b;
            case AND -> a & b;
            case XOR -> a ^ b;
        };
    }

}
