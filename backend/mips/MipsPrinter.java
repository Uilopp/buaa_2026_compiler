package backend.mips;

import backend.mips.model.MipsBasicBlock;
import backend.mips.model.MipsData;
import backend.mips.model.MipsFunction;
import backend.mips.model.MipsInstruction;
import backend.mips.model.MipsModule;

import java.util.ArrayList;
import java.util.List;

// 唯一的生产汇编文本出口。
public final class MipsPrinter {
    public String print(MipsModule module) {
        List<String> lines = new ArrayList<>();
        lines.add(".data");
        for (MipsData data : module.data()) {
            lines.add(data.format());
        }
        lines.add(".text");
        for (MipsInstruction instruction : module.prelude()) {
            lines.add(instruction.format());
        }
        for (MipsFunction function : module.functions()) {
            lines.add("");
            for (MipsBasicBlock block : function.blocks()) {
                lines.add(block.label() + ":");
                for (MipsInstruction instruction : block.instructions()) {
                    lines.add(instruction.format());
                }
            }
        }
        return String.join("\n", lines) + "\n";
    }
}
