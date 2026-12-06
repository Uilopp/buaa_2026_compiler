package ir.model;

import java.util.List;

public record IrReturn(IrValue value) implements IrInstruction {
    public IrType returnType() {
        return value == null ? IrType.VOID : value.type();
    }

    @Override
    public List<IrValue> inputs() {
        return value == null ? List.of() : List.of(value);
    }

    @Override
    public IrInstruction withInputs(List<IrValue> inputs) {
        return new IrReturn(inputs.isEmpty() ? null : inputs.get(0));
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
