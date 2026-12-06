package ir.model;

import java.util.List;
import java.util.Optional;

public record IrCall(IrRegister result, IrType returnType, String functionName,
                     List<IrValue> arguments) implements IrInstruction {
    public IrCall {
        arguments = List.copyOf(arguments);
    }

    @Override
    public Optional<IrRegister> definition() {
        return Optional.ofNullable(result);
    }

    @Override
    public List<IrValue> inputs() {
        return arguments;
    }

    @Override
    public IrInstruction withInputs(List<IrValue> inputs) {
        return new IrCall(result, returnType, functionName, inputs);
    }

    @Override
    public MemoryEffect memoryEffect() {
        return MemoryEffect.READ_WRITE;
    }
}
