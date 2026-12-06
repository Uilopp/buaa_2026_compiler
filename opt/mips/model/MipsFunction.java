package opt.mips.model;

import java.util.List;
import java.util.Objects;

// 函数入口同时是第一个基本块的标签
public record MipsFunction(String name, List<MipsBasicBlock> blocks) {
    public MipsFunction {
        Objects.requireNonNull(name);
        blocks = List.copyOf(blocks);
    }

    public MipsFunction withBlocks(List<MipsBasicBlock> updated) {
        return new MipsFunction(name, updated);
    }
}
