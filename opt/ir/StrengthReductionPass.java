package opt.ir;

import ir.model.*;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

// 二次幂乘除余强度削减；可能为负的有符号除余用符号偏置修正
public final class StrengthReductionPass implements IrPass {

    @Override
    public boolean preservesControlFlow(IrModule before, IrModule after, IrPassContext context) {
        return true;
    }
    private Set<IrRegister> nonNegative = Set.of();

    @Override
    public String name() {
        return "IR 强度削减";
    }

    @Override
    public IrModule run(IrModule input, IrPassContext context) {
        List<IrFunction> functions = new ArrayList<>();
        boolean moduleChanged = false;
        for (IrFunction function : input.functions()) {
            nonNegative = new opt.ir.support.InductionAnalysis(function).nonNegative();
            int serial = 0;
            List<IrBasicBlock> blocks = new ArrayList<>();
            boolean functionChanged = false;
            for (IrBasicBlock block : function.basicBlocks()) {
                List<IrInstruction> instructions = new ArrayList<>();
                boolean blockChanged = false;
                for (IrInstruction instruction : block.instructions()) {
                    if (instruction instanceof IrBinary binary) {
                        int first = instructions.size();
                        serial = reduce(binary, serial, instructions);
                        boolean reduced = instructions.size() != first + 1
                                || instructions.get(first) != binary;
                        blockChanged |= reduced;
                    } else {
                        instructions.add(instruction);
                    }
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

    private int reduce(IrBinary binary, int serial, List<IrInstruction> output) {
        if (binary.opcode() == IrOpcode.MUL) {
            if (binary.right() instanceof IrConstant constant && isPowerOfTwo(constant.value())) {
                output.add(new IrBinary(binary.result(), IrOpcode.SHL, binary.left(),
                        new IrConstant(binary.left().type(), log2(constant.value()))));
                return serial;
            }
            if (binary.left() instanceof IrConstant constant && isPowerOfTwo(constant.value())) {
                output.add(new IrBinary(binary.result(), IrOpcode.SHL, binary.right(),
                        new IrConstant(binary.left().type(), log2(constant.value()))));
                return serial;
            }
        }
        if (binary.opcode() == IrOpcode.UDIV && binary.right() instanceof IrConstant constant
                && isPowerOfTwo(constant.value())) {
            output.add(new IrBinary(binary.result(), IrOpcode.LSHR, binary.left(),
                    new IrConstant(binary.left().type(), log2(constant.value()))));
            return serial;
        }
        if (binary.opcode() == IrOpcode.UREM && binary.right() instanceof IrConstant constant
                && isPowerOfTwo(constant.value())) {
            output.add(new IrBinary(binary.result(), IrOpcode.AND, binary.left(),
                    new IrConstant(binary.left().type(), constant.value() - 1)));
            return serial;
        }
        if (binary.opcode() == IrOpcode.SREM && binary.right() instanceof IrConstant constant
                && isPowerOfTwo(constant.value())) {
            if (nonNegative.contains(binary.left())) {
                output.add(new IrBinary(binary.result(), IrOpcode.AND, binary.left(),
                        new IrConstant(binary.left().type(), constant.value() - 1)));
                return serial;
            }
            reduceSignedPowerTwoRemainder(binary, constant.value(), serial, output);
            return serial + 1;
        }
        if (binary.opcode() == IrOpcode.SDIV && binary.right() instanceof IrConstant constant
                && isPowerOfTwo(constant.value())) {
            if (nonNegative.contains(binary.left())) {
                output.add(new IrBinary(binary.result(), IrOpcode.LSHR, binary.left(),
                        new IrConstant(binary.left().type(), log2(constant.value()))));
                return serial;
            }
            reduceSignedPowerTwoDivision(binary, constant.value(), serial, output);
            return serial + 1;
        }
        output.add(binary);
        return serial;
    }

    private void reduceSignedPowerTwoRemainder(IrBinary binary, int divisor, int serial,
                                                List<IrInstruction> output) {
        int shift = log2(divisor);
        if (shift == 0) {
            output.add(new IrMove(binary.result(), new IrConstant(IrType.I32, 0)));
            return;
        }
        IrRegister sign = temporary(binary.result(), serial, "sign");
        IrRegister bias = temporary(binary.result(), serial, "bias");
        IrRegister biased = temporary(binary.result(), serial, "biased");
        IrRegister quotient = temporary(binary.result(), serial, "quotient");
        IrRegister product = temporary(binary.result(), serial, "product");
        output.add(new IrBinary(sign, IrOpcode.ASHR, binary.left(), new IrConstant(IrType.I32, 31)));
        output.add(new IrBinary(bias, IrOpcode.LSHR, sign, new IrConstant(IrType.I32, 32 - shift)));
        output.add(new IrBinary(biased, IrOpcode.ADD, binary.left(), bias));
        output.add(new IrBinary(quotient, IrOpcode.ASHR, biased, new IrConstant(IrType.I32, shift)));
        output.add(new IrBinary(product, IrOpcode.SHL, quotient, new IrConstant(IrType.I32, shift)));
        output.add(new IrBinary(binary.result(), IrOpcode.SUB, binary.left(), product));
    }

    private void reduceSignedPowerTwoDivision(IrBinary binary, int divisor, int serial,
                                               List<IrInstruction> output) {
        int shift = log2(divisor);
        if (shift == 0) {
            output.add(new IrMove(binary.result(), binary.left()));
            return;
        }
        IrRegister sign = temporary(binary.result(), serial, "sign");
        IrRegister bias = temporary(binary.result(), serial, "bias");
        IrRegister biased = temporary(binary.result(), serial, "biased");
        output.add(new IrBinary(sign, IrOpcode.ASHR, binary.left(), new IrConstant(IrType.I32, 31)));
        output.add(new IrBinary(bias, IrOpcode.LSHR, sign, new IrConstant(IrType.I32, 32 - shift)));
        output.add(new IrBinary(biased, IrOpcode.ADD, binary.left(), bias));
        output.add(new IrBinary(binary.result(), IrOpcode.ASHR, biased, new IrConstant(IrType.I32, shift)));
    }

    private IrRegister temporary(IrRegister original, int serial, String role) {
        return new IrRegister(original.name() + "_sr" + serial + "_" + role, IrType.I32);
    }

    private boolean isPowerOfTwo(int value) {
        return value > 0 && (value & (value - 1)) == 0;
    }

    private int log2(int value) {
        return Integer.numberOfTrailingZeros(value);
    }
}
