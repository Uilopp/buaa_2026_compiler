package backend.mips.mir;

import java.util.List;
import java.util.Objects;

public record MirBasicBlock(String label, List<MirInstruction> instructions) {
    public MirBasicBlock {
        Objects.requireNonNull(label);
        instructions = List.copyOf(instructions);
    }

    public MirBasicBlock withInstructions(List<MirInstruction> updated) {
        return new MirBasicBlock(label, updated);
    }
}
