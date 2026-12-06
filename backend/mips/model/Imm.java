package backend.mips.model;

public record Imm(int value) implements MipsOperand {
    @Override
    public String format() {
        return Integer.toString(value);
    }

    @Override
    public String toString() {
        return format();
    }
}
