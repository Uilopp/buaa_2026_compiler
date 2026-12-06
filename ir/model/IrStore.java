package ir.model;

import java.util.List;

public record IrStore(IrValue value, IrValue pointer) implements IrInstruction {
    @Override
    public List<IrValue> inputs() {
        return List.of(value, pointer);
    }

    @Override
    public IrInstruction withInputs(List<IrValue> inputs) {
        return new IrStore(inputs.get(0), inputs.get(1));
    }

    @Override
    public MemoryEffect memoryEffect() {
        return MemoryEffect.WRITE;
    }
}
