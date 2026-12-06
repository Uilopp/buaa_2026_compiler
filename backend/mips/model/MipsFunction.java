package backend.mips.model;

import java.util.List;
import java.util.Objects;

public record MipsFunction(String name, List<MipsBasicBlock> blocks, FrameInfo frameInfo) {
    public MipsFunction {
        Objects.requireNonNull(name);
        blocks = List.copyOf(blocks);
        Objects.requireNonNull(frameInfo);
    }

    public MipsFunction withBlocks(List<MipsBasicBlock> updated) {
        return new MipsFunction(name, updated, frameInfo);
    }

    public MipsFunction withFrameInfo(FrameInfo updated) {
        return new MipsFunction(name, blocks, updated);
    }
}
