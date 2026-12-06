package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptPass;
import opt.ir.support.IrTransforms;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

// 乘法转移位；一般常数除法使用无符号乘高位魔术数与符号补偿
public final class StrengthReductionPass implements OptPass<IrModule> {
    private boolean generalConstantDivision;
    private java.util.Set<IrRegister> nonNegative = java.util.Set.of();

    private record Magic(int multiplier, int shift) {
    }

    @Override
    public String name() {
        return "IR 强度削减";
    }

    @Override
    public IrModule run(IrModule input, OptConfig config) {
        generalConstantDivision = config.enabled(opt.OptFlag.IR_GENERAL_CONSTANT_DIVISION);
        List<IrFunction> functions = new ArrayList<>();
        for (IrFunction function : input.functions()) {
            nonNegative = new opt.ir.support.InductionAnalysis(function).nonNegative();
            int serial = 0;
            List<IrBasicBlock> blocks = new ArrayList<>();
            for (IrBasicBlock block : function.basicBlocks()) {
                List<IrInstruction> instructions = new ArrayList<>();
                for (IrInstruction instruction : block.instructions()) {
                    if (instruction instanceof IrBinary binary) {
                        serial = reduce(binary, serial, instructions);
                    } else {
                        instructions.add(instruction);
                    }
                }
                blocks.add(IrTransforms.copyBlock(block, instructions));
            }
            functions.add(IrTransforms.copyFunction(function, blocks));
        }
        return IrTransforms.copyModule(input, functions);
    }

    private int reduce(IrBinary binary, int serial, List<IrInstruction> output) {
        if (binary.opcode().equals("mul")) {
            if (binary.right() instanceof IrConstant constant && isPowerOfTwo(constant.value())) {
                output.add(new IrBinary(binary.result(), "shl", binary.left(),
                        new IrConstant(binary.left().type(), log2(constant.value()))));
                return serial;
            }
            if (binary.left() instanceof IrConstant constant && isPowerOfTwo(constant.value())) {
                output.add(new IrBinary(binary.result(), "shl", binary.right(),
                        new IrConstant(binary.left().type(), log2(constant.value()))));
                return serial;
            }
        }
        if (binary.opcode().equals("udiv") && binary.right() instanceof IrConstant constant
                && isPowerOfTwo(constant.value())) {
            output.add(new IrBinary(binary.result(), "lshr", binary.left(),
                    new IrConstant(binary.left().type(), log2(constant.value()))));
            return serial;
        }
        if (binary.opcode().equals("urem") && binary.right() instanceof IrConstant constant
                && isPowerOfTwo(constant.value())) {
            output.add(new IrBinary(binary.result(), "and", binary.left(),
                    new IrConstant(binary.left().type(), constant.value() - 1)));
            return serial;
        }
        if (binary.opcode().equals("srem") && binary.right() instanceof IrConstant constant
                && isPowerOfTwo(constant.value())) {
            if (nonNegative.contains(binary.left())) {
                output.add(new IrBinary(binary.result(), "and", binary.left(),
                        new IrConstant(binary.left().type(), constant.value() - 1)));
                return serial;
            }
            reduceSignedPowerTwoRemainder(binary, constant.value(), serial, output);
            return serial + 1;
        }
        if (binary.opcode().equals("sdiv") && binary.right() instanceof IrConstant constant
                && isPowerOfTwo(constant.value())) {
            if (nonNegative.contains(binary.left())) {
                output.add(new IrBinary(binary.result(), "lshr", binary.left(),
                        new IrConstant(binary.left().type(), log2(constant.value()))));
                return serial;
            }
            reduceSignedPowerTwoDivision(binary, constant.value(), serial, output);
            return serial + 1;
        }
        if (generalConstantDivision && (binary.opcode().equals("sdiv") || binary.opcode().equals("srem"))
                && binary.right() instanceof IrConstant constant) {
            long divisor = Math.abs((long) constant.value());
            if (divisor > 1 && (divisor & (divisor - 1)) != 0) {
                reduceSignedMagic(binary, constant.value(), divisor, serial, output);
                return serial + 1;
            }
        }
        if (generalConstantDivision && (binary.opcode().equals("udiv") || binary.opcode().equals("urem"))
                && binary.right() instanceof IrConstant constant
                && constant.value() > 0 && !isPowerOfTwo(constant.value())) {
            IrRegister quotient = emitMagicDivision(binary.left(), constant.value(), serial, output);
            emitDivisionResult(binary, quotient, output);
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
        output.add(new IrBinary(sign, "ashr", binary.left(), new IrConstant(IrType.I32, 31)));
        output.add(new IrBinary(bias, "lshr", sign, new IrConstant(IrType.I32, 32 - shift)));
        output.add(new IrBinary(biased, "add", binary.left(), bias));
        output.add(new IrBinary(quotient, "ashr", biased, new IrConstant(IrType.I32, shift)));
        output.add(new IrBinary(product, "shl", quotient, new IrConstant(IrType.I32, shift)));
        output.add(new IrBinary(binary.result(), "sub", binary.left(), product));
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
        output.add(new IrBinary(sign, "ashr", binary.left(), new IrConstant(IrType.I32, 31)));
        output.add(new IrBinary(bias, "lshr", sign, new IrConstant(IrType.I32, 32 - shift)));
        output.add(new IrBinary(biased, "add", binary.left(), bias));
        output.add(new IrBinary(binary.result(), "ashr", biased, new IrConstant(IrType.I32, shift)));
    }

    private void reduceSignedMagic(IrBinary binary, int signedDivisor, long divisor,
                                   int serial, List<IrInstruction> output) {
        IrRegister sign = temporary(binary.result(), serial, "sign");
        IrRegister absoluteXor = temporary(binary.result(), serial, "abs_xor");
        IrRegister absolute = temporary(binary.result(), serial, "abs");
        output.add(new IrBinary(sign, "ashr", binary.left(), new IrConstant(IrType.I32, 31)));
        output.add(new IrBinary(absoluteXor, "xor", binary.left(), sign));
        output.add(new IrBinary(absolute, "sub", absoluteXor, sign));
        IrRegister unsignedQuotient = emitMagicDivision(absolute, divisor, serial, output);
        IrRegister quotientSign = sign;
        if (signedDivisor < 0) {
            quotientSign = temporary(binary.result(), serial, "quotient_sign");
            output.add(new IrBinary(quotientSign, "xor", sign, new IrConstant(IrType.I32, -1)));
        }
        IrRegister quotientXor = temporary(binary.result(), serial, "quotient_xor");
        IrRegister quotient = temporary(binary.result(), serial, "quotient");
        output.add(new IrBinary(quotientXor, "xor", unsignedQuotient, quotientSign));
        output.add(new IrBinary(quotient, "sub", quotientXor, quotientSign));
        emitDivisionResult(binary, quotient, output);
    }

    private IrRegister emitMagicDivision(IrValue dividend, long divisor, int serial,
                                         List<IrInstruction> output) {
        Magic magic = magic(divisor);
        IrRegister high = temporary(IrType.I32, serial, "magic_high");
        IrRegister difference = temporary(IrType.I32, serial, "magic_difference");
        IrRegister half = temporary(IrType.I32, serial, "magic_half");
        IrRegister sum = temporary(IrType.I32, serial, "magic_sum");
        output.add(new IrBinary(high, "mulhu", dividend,
                new IrConstant(IrType.I32, magic.multiplier())));
        output.add(new IrBinary(difference, "sub", dividend, high));
        output.add(new IrBinary(half, "lshr", difference, new IrConstant(IrType.I32, 1)));
        output.add(new IrBinary(sum, "add", high, half));
        if (magic.shift() == 0) {
            return sum;
        }
        IrRegister quotient = temporary(IrType.I32, serial, "magic_quotient");
        output.add(new IrBinary(quotient, "lshr", sum, new IrConstant(IrType.I32, magic.shift())));
        return quotient;
    }

    private void emitDivisionResult(IrBinary binary, IrRegister quotient, List<IrInstruction> output) {
        if (binary.opcode().equals("sdiv") || binary.opcode().equals("udiv")) {
            output.add(new IrMove(binary.result(), quotient));
            return;
        }
        IrRegister product = temporary(binary.result(), 0, "magic_product");
        output.add(new IrBinary(product, "mul", quotient, binary.right()));
        output.add(new IrBinary(binary.result(), "sub", binary.left(), product));
    }

    private Magic magic(long divisor) {
        BigInteger d = BigInteger.valueOf(divisor);
        int k = d.subtract(BigInteger.ONE).bitLength();
        BigInteger magic = BigInteger.ONE.shiftLeft(32 + k).add(d).subtract(BigInteger.ONE)
                .divide(d).subtract(BigInteger.ONE.shiftLeft(32));
        return new Magic(magic.intValue(), k - 1);
    }

    private IrRegister temporary(IrRegister original, int serial, String role) {
        return new IrRegister(original.name() + "_sr" + serial + "_" + role, IrType.I32);
    }

    private IrRegister temporary(IrType type, int serial, String role) {
        return new IrRegister("_sr" + serial + "_" + role, type);
    }

    private boolean isPowerOfTwo(int value) {
        return value > 0 && (value & (value - 1)) == 0;
    }

    private int log2(int value) {
        return Integer.numberOfTrailingZeros(value);
    }
}
