package backend.mips.mir;

import java.util.Objects;

public record VirtualReg(String name) implements RegisterRef {
    public VirtualReg {
        Objects.requireNonNull(name);
        if (!name.startsWith("%v") || name.length() < 3) {
            throw new IllegalArgumentException("非法虚拟寄存器: " + name);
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
