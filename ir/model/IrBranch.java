package ir.model;

import java.util.List;

public record IrBranch(IrValue condition, String trueLabel,
                       String falseLabel) implements IrInstruction {
    @Override
    public List<IrValue> inputs() {
        return List.of(condition);
    }

    @Override
    public IrInstruction withInputs(List<IrValue> inputs) {
        return new IrBranch(inputs.get(0), trueLabel, falseLabel);
    }

    @Override
    public boolean isTerminator() {
        return true;
    }

    @Override
    public MemoryEffect memoryEffect() {
        return MemoryEffect.CONTROL;
    }
}
