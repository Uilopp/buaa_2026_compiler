package backend.mips.model;

import java.util.List;
import java.util.Objects;

public record MipsBasicBlock(String label, List<MipsInstruction> instructions) {
    public MipsBasicBlock {
        Objects.requireNonNull(label);
        instructions = List.copyOf(instructions);
    }

    public MipsBasicBlock withInstructions(List<MipsInstruction> updated) {
        return new MipsBasicBlock(label, updated);
    }
}
