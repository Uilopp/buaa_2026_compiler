package backend.mips.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

// 所有机器级 Pass 共用的类型化指令模型。
public record MipsInstruction(MipsOpcode opcode, List<MipsOperand> operands, FrameRole frameRole) {
    public enum FrameRole {
        NONE, PROLOGUE, EPILOGUE
    }

    public MipsInstruction {
        Objects.requireNonNull(opcode);
        operands = List.copyOf(operands);
        Objects.requireNonNull(frameRole);
    }

    public MipsInstruction(MipsOpcode opcode, List<MipsOperand> operands) {
        this(opcode, operands, FrameRole.NONE);
    }

    public static MipsInstruction of(MipsOpcode opcode, MipsOperand... operands) {
        return new MipsInstruction(opcode, List.of(operands));
    }

    public static MipsInstruction of(MipsOpcode opcode, FrameRole role, MipsOperand... operands) {
        return new MipsInstruction(opcode, List.of(operands), role);
    }

    public String format() {
        return operands.isEmpty() ? "    " + opcode.text()
                : "    " + opcode.text() + " " + operands.stream()
                        .map(MipsOperand::format).collect(java.util.stream.Collectors.joining(", "));
    }

    public MipsInstruction withOpcode(MipsOpcode value) {
        return new MipsInstruction(value, operands, frameRole);
    }

    public MipsInstruction withOperand(int index, MipsOperand value) {
        List<MipsOperand> updated = new ArrayList<>(operands);
        updated.set(index, value);
        return new MipsInstruction(opcode, updated, frameRole);
    }

    public MipsInstruction withFrameRole(FrameRole role) {
        return new MipsInstruction(opcode, operands, role);
    }

    public MipsOperand operand(int index) {
        return operands.get(index);
    }

    public Reg reg(int index) {
        return (Reg) operands.get(index);
    }

    public Imm imm(int index) {
        return (Imm) operands.get(index);
    }

    public LabelRef label(int index) {
        return (LabelRef) operands.get(index);
    }

    public MemRef mem(int index) {
        return (MemRef) operands.get(index);
    }

    public MemRef fpAddress() {
        if (operands.size() != 2 || !(operands.get(1) instanceof MemRef memory)
                || !memory.base().equals(Reg.FP)) {
            return null;
        }
        return memory;
    }

    public StackSlot directWordSlot() {
        if (opcode != MipsOpcode.LW && opcode != MipsOpcode.SW) {
            return null;
        }
        MemRef address = fpAddress();
        return address == null ? null : new StackSlot(address.offset());
    }

    public List<Integer> readOperandIndices() {
        return switch (opcode) {
            case MOVE, JR -> List.of(operands.size() - 1);
            case SW, SB -> List.of(0, 1);
            case LW, LBU -> List.of(1);
            case ADDIU, XORI, ANDI, SLTIU, SLL, SRL, SRA -> List.of(1);
            case ADDU, SUBU, XOR, AND, SLT, SLTU -> List.of(1, 2);
            case MULT, MULTU, DIV, DIVU, BNE, BEQ -> List.of(0, 1);
            default -> List.of();
        };
    }

    public List<Reg> readRegisters() {
        return switch (opcode) {
            case MOVE -> List.of(reg(1));
            case JR -> List.of(reg(0));
            case SW, SB -> List.of(reg(0), mem(1).base());
            case LW, LBU -> List.of(mem(1).base());
            case ADDIU, XORI, ANDI, SLTIU, SLL, SRL, SRA -> List.of(reg(1));
            case ADDU, SUBU, XOR, AND, SLT, SLTU -> List.of(reg(1), reg(2));
            case MULT, MULTU, DIV, DIVU, BNE, BEQ -> List.of(reg(0), reg(1));
            case JAL -> List.of(Reg.A0, Reg.A1, Reg.A2, Reg.A3);
            case SYSCALL -> List.of(Reg.V0, Reg.A0, Reg.A1);
            default -> List.of();
        };
    }

    public List<Reg> writeRegisters() {
        return switch (opcode) {
            case MOVE, LI, LA, ADDIU, ADDU, SUBU, XOR, XORI, ANDI, AND,
                    SLT, SLTU, SLTIU, SLL, SRL, SRA, MFLO, MFHI, LW, LBU -> List.of(reg(0));
            case MULT, MULTU, DIV, DIVU -> List.of(Reg.HI, Reg.LO);
            case JAL -> List.of(Reg.RA);
            case SYSCALL -> List.of(Reg.V0);
            default -> List.of();
        };
    }

    public boolean isControlBoundary() {
        return opcode.isControlBoundary();
    }

    public boolean isBranch() {
        return opcode.isBranch();
    }

    public boolean isJump() {
        return opcode == MipsOpcode.J;
    }

    public LabelRef branchTarget() {
        return label(isBranch() ? 2 : 0);
    }
}
