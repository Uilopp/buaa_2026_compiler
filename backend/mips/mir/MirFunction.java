package backend.mips.mir;

import java.util.List;
import java.util.Objects;

public record MirFunction(String name, List<VirtualReg> parameters,
                          List<MirBasicBlock> blocks, MirFrameInfo frame) {
    public MirFunction {
        Objects.requireNonNull(name);
        parameters = List.copyOf(parameters);
        blocks = List.copyOf(blocks);
        Objects.requireNonNull(frame);
    }
}
