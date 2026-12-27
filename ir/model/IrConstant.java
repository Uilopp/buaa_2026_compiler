package ir.model;

public record IrConstant(IrType type, int value) implements IrValue {
    public IrConstant {
        if (type == IrType.VOID || !(type.isInteger() || type.isPointer())
                || (type.isPointer() && value != 0)) {
            throw new IllegalArgumentException("常量必须是整数或空指针");
        }
        if (type == IrType.I8) {
            value &= 0xff;
        } else if (type == IrType.I1) {
            value = value == 0 ? 0 : 1;
        }
    }

    @Override
    public String reference() {
        return type.isPointer() ? "null" : Integer.toString(value);
    }

    public static boolean isZero(IrValue value) {
        return value instanceof IrConstant constant && constant.value == 0;
    }

    public static boolean isOne(IrValue value) {
        return value instanceof IrConstant constant && constant.value == 1;
    }

    public static IrConstant zero(IrType type) {
        return new IrConstant(type, 0);
    }
}
