package ir.model;

import java.util.Objects;

public final class IrType {
    public enum Kind { VOID, INTEGER, POINTER, ARRAY }

    public static final IrType VOID = new IrType(Kind.VOID, 0, null, 0);
    public static final IrType I1 = new IrType(Kind.INTEGER, 1, null, 0);
    public static final IrType I8 = new IrType(Kind.INTEGER, 8, null, 0);
    public static final IrType I32 = new IrType(Kind.INTEGER, 32, null, 0);

    private final Kind kind;
    private final int bits;
    private final IrType elementType;
    private final int arrayLength;

    private IrType(Kind kind, int bits, IrType elementType, int arrayLength) {
        this.kind = kind;
        this.bits = bits;
        this.elementType = elementType;
        this.arrayLength = arrayLength;
    }

    public static IrType pointerTo(IrType elementType) {
        return new IrType(Kind.POINTER, 0, elementType, 0);
    }

    public static IrType arrayOf(IrType elementType, int length) {
        return new IrType(Kind.ARRAY, 0, elementType, length);
    }

    public Kind kind() {
        return kind;
    }

    public int bits() {
        return bits;
    }

    public IrType elementType() {
        return elementType;
    }

    public int arrayLength() {
        return arrayLength;
    }

    public boolean isInteger() {
        return kind == Kind.INTEGER;
    }

    public boolean isPointer() {
        return kind == Kind.POINTER;
    }

    public boolean isArray() {
        return kind == Kind.ARRAY;
    }

    public String llvmName() {
        return switch (kind) {
            case VOID -> "void";
            case INTEGER -> "i" + bits;
            case POINTER -> elementType.llvmName() + "*";
            case ARRAY -> "[" + arrayLength + " x " + elementType.llvmName() + "]";
        };
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof IrType type && kind == type.kind && bits == type.bits
                && arrayLength == type.arrayLength
                && Objects.equals(elementType, type.elementType);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, bits, elementType, arrayLength);
    }

    @Override
    public String toString() {
        return llvmName();
    }
}
