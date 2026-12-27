package opt.mips;

import opt.OptConfig;
import opt.PassContext;

import java.util.Objects;

public record MipsPassContext(OptConfig config) implements PassContext {
    public MipsPassContext {
        Objects.requireNonNull(config);
    }
}
