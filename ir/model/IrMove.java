package ir.model;

import java.util.List;
import java.util.Optional;

// 常量或复制传播使用的统一赋值指令
public record IrMove(IrRegister result, IrValue value) implements IrInstruction {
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
        return new IrMove(result, inputs.get(0));
    }
}
