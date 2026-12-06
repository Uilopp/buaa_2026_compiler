package ir.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

// 汇合点根据前驱基本块选择值
public record IrPhi(IrRegister result, List<IrPhiOperand> operands) implements IrInstruction {
    public IrPhi {
        operands = List.copyOf(operands);
    }

    @Override
    public Optional<IrRegister> definition() {
        return Optional.of(result);
    }

    @Override
    public List<IrValue> inputs() {
        return operands.stream().map(IrPhiOperand::value).toList();
    }

    @Override
    public IrInstruction withInputs(List<IrValue> inputs) {
        List<IrPhiOperand> updated = new ArrayList<>();
        for (int i = 0; i < operands.size(); i++) {
            updated.add(new IrPhiOperand(operands.get(i).label(), inputs.get(i)));
        }
        return new IrPhi(result, updated);
    }
}
