package ir.model;

import java.util.List;
import java.util.Optional;

public record IrLoad(IrRegister result, IrValue pointer) implements IrInstruction {
    @Override
    public Optional<IrRegister> definition() {
        return Optional.of(result);
    }

    @Override
    public List<IrValue> inputs() {
        return List.of(pointer);
    }

    @Override
    public IrInstruction withInputs(List<IrValue> inputs) {
        return new IrLoad(result, inputs.get(0));
    }

    @Override
    public MemoryEffect memoryEffect() {
        return MemoryEffect.READ;
    }
}
