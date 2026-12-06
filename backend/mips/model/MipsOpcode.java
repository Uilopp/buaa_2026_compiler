package backend.mips.model;

import java.util.Locale;

public enum MipsOpcode {
    MOVE, JR, SW, SB, LW, LBU, ADDIU, XORI, ANDI, SLTIU, SLL, SRL, SRA,
    ADDU, SUBU, XOR, AND, SLT, SLTU, MULT, MULTU, DIV, DIVU, BNE, BEQ,
    JAL, SYSCALL, LI, LA, MFLO, MFHI, J;

    private final String text = name().toLowerCase(Locale.ROOT);

    public String text() {
        return text;
    }

    public static MipsOpcode fromText(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }

    public boolean isBranch() {
        return this == BNE || this == BEQ;
    }

    public boolean isControlBoundary() {
        return this == J || this == JAL || this == JR || isBranch() || this == SYSCALL;
    }
}
