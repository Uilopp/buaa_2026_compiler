package backend.mips.mir;

import backend.mips.model.MipsOpcode;
import backend.mips.model.Reg;

import java.util.ArrayList;
import java.util.List;

// MIR 操作数带有明确读写语义。调用和系统调用的破坏集合在这里统一声明，生成器和分配器不再各猜一套。
public record MirInstruction(MipsOpcode opcode, List<MirOperand> operands) {
    public MirInstruction {
        operands = List.copyOf(operands);
    }

    public static MirInstruction of(MipsOpcode opcode, MirOperand... operands) {
        return new MirInstruction(opcode, List.of(operands));
    }

    public MirOperand operand(int index) {
        return operands.get(index);
    }

    public RegisterRef register(int index) {
        MirOperand operand = operands.get(index);
        if (operand instanceof RegisterRef register) {
            return register;
        }
        if (operand instanceof MirMemRef memory) {
            return memory.base();
        }
        throw new IllegalArgumentException("MIR 操作数不是寄存器: " + operand);
    }

    public MirMemRef memory(int index) {
        return (MirMemRef) operands.get(index);
    }

    public MirImmediate immediate(int index) {
        return (MirImmediate) operands.get(index);
    }

    public MirLabel label(int index) {
        return (MirLabel) operands.get(index);
    }

    public boolean isBranch() {
        return opcode.isBranch();
    }

    public boolean isJump() {
        return opcode == MipsOpcode.J;
    }

    public boolean isReturn() {
        return opcode == MipsOpcode.JR;
    }

    public List<RegisterRef> reads() {
        List<RegisterRef> result = new ArrayList<>();
        for (int index : readIndices()) {
            result.add(register(index));
        }
        return List.copyOf(result);
    }

    public List<RegisterRef> writes() {
        return switch (opcode) {
            case MOVE, LI, LA, ADDIU, ADDU, SUBU, XOR, XORI, ANDI, AND,
                    SLT, SLTU, SLTIU, SLL, SRL, SRA, MFLO, MFHI, LW, LBU -> List.of(register(0));
            case MULT, DIV, DIVU -> List.of(Reg.HI, Reg.LO);
            case JAL, SYSCALL -> callerSavedClobbers();
            default -> List.of();
        };
    }

    private List<Integer> readIndices() {
        return switch (opcode) {
            case MOVE, JR -> List.of(operands.size() - 1);
            case SW, SB -> List.of(0, 1);
            case LW, LBU -> List.of(1);
            case ADDIU, XORI, ANDI, SLTIU, SLL, SRL, SRA -> List.of(1);
            case ADDU, SUBU, XOR, AND, SLT, SLTU -> List.of(1, 2);
            case MULT, DIV, DIVU, BNE, BEQ -> List.of(0, 1);
            default -> List.of();
        };
    }

    private List<RegisterRef> callerSavedClobbers() {
        return List.of(Reg.RA, Reg.V0, Reg.V1, Reg.A0, Reg.A1, Reg.A2, Reg.A3,
                Reg.T0, Reg.T1, Reg.T2, Reg.T3, Reg.T4, Reg.T5, Reg.T6, Reg.T7, Reg.T8, Reg.T9);
    }

    public MirInstruction replaceRegisters(
            java.util.function.Function<RegisterRef, RegisterRef> replacement) {
        List<MirOperand> updated = new ArrayList<>(operands);
        for (int i = 0; i < updated.size(); i++) {
            MirOperand operand = updated.get(i);
            if (operand instanceof RegisterRef register) {
                updated.set(i, replacement.apply(register));
            } else if (operand instanceof MirMemRef memory) {
                updated.set(i, new MirMemRef(replacement.apply(memory.base()), memory.offset()));
            }
        }
        return new MirInstruction(opcode, updated);
    }
}
