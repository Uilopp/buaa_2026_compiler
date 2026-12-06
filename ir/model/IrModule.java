package ir.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class IrModule {
    private final List<IrGlobalVariable> globals = new ArrayList<>();
    private final List<IrFunction> functions = new ArrayList<>();
    private final Set<String> runtimeFunctions = new LinkedHashSet<>();

    public List<IrGlobalVariable> globals() {
        return Collections.unmodifiableList(globals);
    }

    public List<IrFunction> functions() {
        return Collections.unmodifiableList(functions);
    }

    public Set<String> runtimeFunctions() {
        return Collections.unmodifiableSet(runtimeFunctions);
    }

    public void addGlobal(IrGlobalVariable global) {
        globals.add(global);
    }

    public void addFunction(IrFunction function) {
        functions.add(function);
    }

    public void useRuntime(String name) {
        runtimeFunctions.add(name);
    }
}
