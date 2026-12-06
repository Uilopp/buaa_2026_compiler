package backend.mips.model;

import backend.mips.MipsPrinter;

import java.util.ArrayList;
import java.util.List;

public record MipsModule(List<MipsData> data, List<MipsInstruction> prelude,
                         List<MipsFunction> functions) {
    public MipsModule {
        data = List.copyOf(data);
        prelude = List.copyOf(prelude);
        functions = List.copyOf(functions);
    }

    public MipsModule withFunctions(List<MipsFunction> updated) {
        return new MipsModule(data, prelude, updated);
    }

    public MipsModule replaceFunction(int index, MipsFunction function) {
        List<MipsFunction> updated = new ArrayList<>(functions);
        updated.set(index, function);
        return withFunctions(updated);
    }

    public String render() {
        return new MipsPrinter().print(this);
    }
}
