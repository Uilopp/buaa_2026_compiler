package ir.model;

import java.util.Optional;

public record IrAlloca(IrRegister result, IrType allocatedType) implements IrInstruction {
    @Override
    public Optional<IrRegister> definition() {
        return Optional.of(result);
    }
}
