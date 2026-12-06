package opt.mips.model;

import java.util.ArrayList;
import java.util.List;

// MIPS 模块：数据区原始行、正文入口指令和结构化函数
public record MipsModule(List<String> dataLines, List<MipsInstruction> prelude,
                         List<MipsFunction> functions) {
    public MipsModule {
        dataLines = List.copyOf(dataLines);
        prelude = List.copyOf(prelude);
        functions = List.copyOf(functions);
    }

    public MipsModule withFunctions(List<MipsFunction> updated) {
        return new MipsModule(dataLines, prelude, updated);
    }

    public MipsModule replaceFunction(int index, MipsFunction function) {
        List<MipsFunction> updated = new ArrayList<>(functions);
        updated.set(index, function);
        return withFunctions(updated);
    }

    public String render() {
        return MipsAssembly.text(this);
    }
}
