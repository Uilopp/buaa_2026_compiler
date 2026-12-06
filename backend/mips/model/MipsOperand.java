package backend.mips.model;

public sealed interface MipsOperand permits Reg, Imm, LabelRef, MemRef {
    String format();
}
