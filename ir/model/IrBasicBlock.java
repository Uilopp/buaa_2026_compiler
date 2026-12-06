package ir.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class IrBasicBlock {
    private final String label;
    private final List<IrInstruction> instructions = new ArrayList<>();

    public IrBasicBlock(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public List<IrInstruction> instructions() {
        return Collections.unmodifiableList(instructions);
    }

    public void addInstruction(IrInstruction instruction) {
        if (isTerminated()) {
            throw new IllegalStateException("基本块 " + label + " 已经有终结指令");
        }
        instructions.add(instruction);
    }

    public boolean isTerminated() {
        if (instructions.isEmpty()) {
            return false;
        }
        IrInstruction last = instructions.get(instructions.size() - 1);
        return last.isTerminator();
    }
}
