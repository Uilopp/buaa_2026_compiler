package backend.mips.model;

import java.util.Objects;

public record MemRef(Reg base, int offset) implements MipsOperand {
    public MemRef {
        Objects.requireNonNull(base);
    }

    @Override
    public String format() {
        return offset + "(" + base.name() + ")";
    }

    @Override
    public String toString() {
        return format();
    }
}
