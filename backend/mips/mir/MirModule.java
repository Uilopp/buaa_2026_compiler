package backend.mips.mir;

import backend.mips.model.MipsData;

import java.util.List;

public record MirModule(List<MipsData> data, List<MirInstruction> prelude,
                        List<MirFunction> functions) {
    public MirModule {
        data = List.copyOf(data);
        prelude = List.copyOf(prelude);
        functions = List.copyOf(functions);
    }
}
