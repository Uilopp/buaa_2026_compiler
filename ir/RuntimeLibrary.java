package ir;

import ir.model.IrType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class RuntimeLibrary {
    public record Signature(String name, IrType returnType, List<IrType> parameterTypes) {
    }

    private static final Map<String, Signature> SIGNATURES = new LinkedHashMap<>();

    static {
        register("get_int", IrType.I32);
        register("get_char", IrType.I8);
        register("get_string", IrType.VOID, IrType.pointerTo(IrType.I8), IrType.I32);
        register("put_int", IrType.VOID, IrType.I32);
        register("put_char", IrType.VOID, IrType.I8);
        register("put_string", IrType.VOID, IrType.pointerTo(IrType.I8));
    }

    private RuntimeLibrary() {
    }

    private static void register(String name, IrType returnType, IrType... parameterTypes) {
        SIGNATURES.put(name, new Signature(name, returnType, List.of(parameterTypes)));
    }

    public static Signature signature(String name) {
        return SIGNATURES.get(name);
    }

    public static List<Signature> signatures() {
        return List.copyOf(SIGNATURES.values());
    }
}
