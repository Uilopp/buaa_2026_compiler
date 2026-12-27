package ir.model;

import java.util.List;
import java.util.Optional;

public record IrCompare(IrRegister result, ComparePredicate predicate,
                        IrValue left, IrValue right) implements IrInstruction {
    @Override
    public Optional<IrRegister> definition() {
        return Optional.of(result);
    }

    @Override
    public List<IrValue> inputs() {
        return List.of(left, right);
    }

    @Override
    public IrInstruction withInputs(List<IrValue> inputs) {
        return new IrCompare(result, predicate, inputs.get(0), inputs.get(1));
    }
}
