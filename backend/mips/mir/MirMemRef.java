package backend.mips.mir;

import java.util.Objects;

public record MirMemRef(RegisterRef base, int offset) implements MirOperand {
    public MirMemRef {
        Objects.requireNonNull(base);
    }
}
