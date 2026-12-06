package ir.model;

public record IrRegister(String name, IrType type) implements IrValue {
    @Override
    public String reference() {
        return "%" + name;
    }
}
