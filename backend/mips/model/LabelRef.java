package backend.mips.model;

import java.util.Objects;

public record LabelRef(String name) implements MipsOperand {
    public LabelRef {
        Objects.requireNonNull(name);
        if (name.isBlank()) {
            throw new IllegalArgumentException("MIPS 标签不能为空");
        }
    }

    @Override
    public String format() {
        return name;
    }

    @Override
    public String toString() {
        return name;
    }
}
