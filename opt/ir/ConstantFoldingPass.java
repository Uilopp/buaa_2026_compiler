package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptPass;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.List;

// 常量折叠 代数恒等式和零偏移地址计算
public final class ConstantFoldingPass implements OptPass<IrModule> {
    @Override
    public String name() {
        return "IR 常量折叠";
    }

    @Override
    public IrModule run(IrModule input, OptConfig config) {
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
            if (binary.opcode().equals("add")) {
                if (isZero(binary.left())) {
                    return new IrMove(binary.result(), binary.right());
                }
                if (isZero(binary.right())) {
                    return new IrMove(binary.result(), binary.left());
                }
            }
            if (binary.opcode().equals("sub")) {
                if (isZero(binary.right())) {
                    return new IrMove(binary.result(), binary.left());
                }
                if (binary.left().equals(binary.right())) {
                    return new IrMove(binary.result(), zero(binary.result().type()));
                }
            }
            if (binary.opcode().equals("mul")) {
                if (isZero(binary.left()) || isZero(binary.right())) {
                    return new IrMove(binary.result(), zero(binary.result().type()));
                }
                if (isOne(binary.left())) {
                    return new IrMove(binary.result(), binary.right());
                }
                if (isOne(binary.right())) {
                    return new IrMove(binary.result(), binary.left());
                }
            }
            if ((binary.opcode().equals("sdiv") || binary.opcode().equals("udiv"))
                    && isOne(binary.right())) {
                return new IrMove(binary.result(), binary.left());
            }
            if ((binary.opcode().equals("srem") || binary.opcode().equals("urem"))
                    && isOne(binary.right())) {
                return new IrMove(binary.result(), zero(binary.result().type()));
            }
        }
        if (instruction instanceof IrCompare compare
                && compare.left() instanceof IrConstant left
                && compare.right() instanceof IrConstant right) {
            int a = left.value();
            int b = right.value();
            boolean value = switch (compare.predicate()) {
                case "eq" -> a == b;
                case "ne" -> a != b;
                case "slt" -> a < b;
                case "sgt" -> a > b;
                case "sle" -> a <= b;
                case "sge" -> a >= b;
                case "ult" -> Integer.compareUnsigned(a, b) < 0;
                case "ugt" -> Integer.compareUnsigned(a, b) > 0;
                case "ule" -> Integer.compareUnsigned(a, b) <= 0;
                case "uge" -> Integer.compareUnsigned(a, b) >= 0;
                default -> throw new IllegalArgumentException("未知比较 " + compare.predicate());
            };
            return new IrMove(compare.result(), new IrConstant(IrType.I1, value ? 1 : 0));
        }
        if (instruction instanceof IrCast cast && cast.value() instanceof IrConstant constant) {
            return new IrMove(cast.result(), new IrConstant(cast.targetType(), constant.value()));
        }
        if (instruction instanceof IrGep gep && gep.indices().stream().allMatch(this::isZero)
                && !gep.pointer().type().equals(gep.result().type())) {
            return new IrCast(gep.result(), "bitcast", gep.pointer(), gep.result().type());
        }
        if (instruction instanceof IrBranch branch
                && branch.condition() instanceof IrConstant condition) {
            return new IrJump(condition.value() != 0 ? branch.trueLabel() : branch.falseLabel());
        }
        return instruction;
    }

    private Integer evaluate(String opcode, IrConstant left, IrConstant right) {
        int a = left.value();
        int b = right.value();
        if ((opcode.equals("sdiv") || opcode.equals("udiv")
                || opcode.equals("srem") || opcode.equals("urem")) && b == 0) {
            return null;
        }
        return switch (opcode) {
            case "add" -> a + b;
            case "sub" -> a - b;
            case "mul" -> a * b;
            case "mulhu" -> (int) ((Integer.toUnsignedLong(a) * Integer.toUnsignedLong(b)) >>> 32);
            case "sdiv" -> a == Integer.MIN_VALUE && b == -1 ? Integer.MIN_VALUE : a / b;
            case "udiv" -> Integer.divideUnsigned(a, b);
            case "srem" -> a == Integer.MIN_VALUE && b == -1 ? 0 : a % b;
            case "urem" -> Integer.remainderUnsigned(a, b);
            case "shl" -> a << b;
            case "ashr" -> a >> b;
            case "lshr" -> a >>> b;
            case "and" -> a & b;
            case "xor" -> a ^ b;
            default -> null;
        };
    }

    private boolean isZero(IrValue value) {
        return value instanceof IrConstant constant && constant.value() == 0;
    }

    private boolean isOne(IrValue value) {
        return value instanceof IrConstant constant && constant.value() == 1;
    }

    private IrConstant zero(IrType type) {
        return new IrConstant(type, 0);
    }
}
