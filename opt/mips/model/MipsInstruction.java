package opt.mips.model;

import java.util.List;
import java.util.Optional;

// 所有机器级 Pass 共用的指令模型
public record MipsInstruction(String opcode, List<String> operands) {
    public MipsInstruction {
        operands = List.copyOf(operands);
    }

    public static Optional<MipsInstruction> parse(String raw) {
        String line = raw.trim();
        if (line.isEmpty() || line.endsWith(":") || line.startsWith(".")) {
            return Optional.empty();
        }
        String[] parts = line.split("\\s+", 2);
        if (parts.length < 2) {
            return Optional.of(new MipsInstruction(parts[0], List.of()));
        }
        List<String> operands = java.util.Arrays.stream(parts[1].split(","))
                .map(String::trim).toList();
        return Optional.of(new MipsInstruction(parts[0], operands));
    }

    public String format() {
        return operands.isEmpty() ? "    " + opcode
                : "    " + opcode + " " + String.join(", ", operands);
    }

    public MipsInstruction withOpcode(String value) {
        return new MipsInstruction(value, operands);
    }

    public MipsInstruction withOperand(int index, String value) {
        List<String> updated = new java.util.ArrayList<>(operands);
        updated.set(index, value);
        return new MipsInstruction(opcode, updated);
    }

    public String fpAddress() {
        if (operands.size() != 2 || !operands.get(1).endsWith("($fp)")) {
            return null;
        }
        return operands.get(1);
    }

    public String directWordSlot() {
        return (opcode.equals("lw") || opcode.equals("sw")) ? fpAddress() : null;
    }

    public List<Integer> readOperandIndices() {
        return switch (opcode) {
            case "move", "jr" -> List.of(operands.size() - 1);
            case "sw", "sb" -> List.of(0, 1);
            case "lw", "lbu" -> List.of(1);
            case "addiu", "xori", "andi", "sltiu", "sll", "srl", "sra" -> List.of(1);
            case "addu", "subu", "xor", "and", "slt", "sltu" -> List.of(1, 2);
            case "mult", "multu", "div", "divu", "bne", "beq" -> List.of(0, 1);
            default -> List.of();
        };
    }

    public List<String> readRegisters() {
        return switch (opcode) {
            case "move" -> List.of(operands.get(1));
            case "jr" -> List.of(operands.get(0));
            case "sw", "sb" -> List.of(operands.get(0), baseRegister(operands.get(1)));
            case "lw", "lbu" -> List.of(baseRegister(operands.get(1)));
            case "addiu", "xori", "andi", "sltiu", "sll", "srl", "sra" ->
                    List.of(operands.get(1));
            case "addu", "subu", "xor", "and", "slt", "sltu" ->
                    List.of(operands.get(1), operands.get(2));
            case "mult", "multu", "div", "divu", "bne", "beq" ->
                    List.of(operands.get(0), operands.get(1));
            case "jal" -> List.of("$a0", "$a1", "$a2", "$a3");
            case "syscall" -> List.of("$v0", "$a0", "$a1");
            default -> List.of();
        };
    }

    public List<String> writeRegisters() {
        return switch (opcode) {
            case "move", "li", "la", "addiu", "addu", "subu", "xor", "xori", "andi", "and",
                    "slt", "sltu", "sltiu", "sll", "srl", "sra", "mflo", "mfhi", "lw", "lbu" ->
                    List.of(operands.get(0));
            case "mult", "multu", "div", "divu" -> List.of("$hi", "$lo");
            case "jal" -> List.of("$ra");
            case "syscall" -> List.of("$v0");
            default -> List.of();
        };
    }

    public boolean isControlBoundary() {
        return opcode.equals("j") || opcode.equals("jal") || opcode.equals("jr")
                || opcode.equals("bne") || opcode.equals("beq") || opcode.equals("syscall");
    }

    public static String baseRegister(String address) {
        int left = address.lastIndexOf('(');
        int right = address.lastIndexOf(')');
        return left >= 0 && right >= 0 ? address.substring(left + 1, right) : "";
    }
}
