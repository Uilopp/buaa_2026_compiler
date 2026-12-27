package ir.model;

import java.util.List;
import java.util.Optional;

public record IrBinary(IrRegister result, IrOpcode opcode,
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
        return new IrBinary(result, opcode, inputs.get(0), inputs.get(1));
    }
}
