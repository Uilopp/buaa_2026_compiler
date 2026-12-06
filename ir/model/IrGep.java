package ir.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public record IrGep(IrRegister result, IrType sourceType, IrValue pointer,
                    List<IrValue> indices) implements IrInstruction {
    public IrGep {
        indices = List.copyOf(indices);
    }

    @Override
    public Optional<IrRegister> definition() {
        return Optional.of(result);
    }

    @Override
    public List<IrValue> inputs() {
        List<IrValue> result = new ArrayList<>();
        result.add(pointer);
        result.addAll(indices);
        return result;
    }

    @Override
    public IrInstruction withInputs(List<IrValue> inputs) {
        return new IrGep(result, sourceType, inputs.get(0), inputs.subList(1, inputs.size()));
    }
}
