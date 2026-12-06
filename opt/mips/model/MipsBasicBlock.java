package opt.mips.model;

import java.util.List;
import java.util.Objects;

// 一个标签及其后的顺序指令；控制流由指令中的目标标签表达
public record MipsBasicBlock(String label, List<MipsInstruction> instructions) {
    public MipsBasicBlock {
        Objects.requireNonNull(label);
        instructions = List.copyOf(instructions);
    }

    public MipsBasicBlock withInstructions(List<MipsInstruction> updated) {
        return new MipsBasicBlock(label, updated);
    }
}
