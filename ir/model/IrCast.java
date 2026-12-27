package ir.model;

import java.util.List;
import java.util.Optional;

public record IrCast(IrRegister result, CastOpcode opcode,
                     IrValue value, IrType targetType) implements IrInstruction {
    @Override
    public Optional<IrRegister> definition() {
        return Optional.of(result);
    }

    @Override
    public List<IrValue> inputs() {
        return List.of(value);
    }

    @Override
    public IrInstruction withInputs(List<IrValue> inputs) {
        return new IrCast(result, opcode, inputs.get(0), targetType);
    }
}
