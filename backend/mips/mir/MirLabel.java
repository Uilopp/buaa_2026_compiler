package backend.mips.mir;

import java.util.Objects;

public record MirLabel(String name) implements MirOperand {
    public MirLabel {
        Objects.requireNonNull(name);
    }
}
