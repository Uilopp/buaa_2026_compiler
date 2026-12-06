package ir.model;

import java.util.List;

public final class IrGlobalVariable implements IrValue {
    private final String name;
    private final IrType valueType;
    private final List<IrConstant> initializer;
    private final boolean privateConstant;

    public IrGlobalVariable(String name, IrType valueType,
                            List<IrConstant> initializer, boolean privateConstant) {
        this.name = name;
        this.valueType = valueType;
        this.initializer = List.copyOf(initializer);
        this.privateConstant = privateConstant;
    }

    public String name() {
        return name;
    }

    public IrType valueType() {
        return valueType;
    }

    public List<IrConstant> initializer() {
        return initializer;
    }

    public boolean privateConstant() {
        return privateConstant;
    }

    public boolean isZeroInitialized() {
        return initializer.stream().allMatch(value -> value.value() == 0);
    }

    @Override
    public IrType type() {
        return IrType.pointerTo(valueType);
    }

    @Override
    public String reference() {
        return "@" + name;
    }
}
