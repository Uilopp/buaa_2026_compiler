package backend.mips.mir;

import java.util.stream.Collectors;

// 分配前 MIR 的只读文本视图，供调试和回归定位使用，不进入最终汇编管线。
public final class MirPrinter {
    public String print(MirModule module) {
        StringBuilder output = new StringBuilder();
        for (MirFunction function : module.functions()) {
            output.append("mir @").append(function.name()).append("(");
            output.append(function.parameters().stream().map(VirtualReg::name)
                    .collect(Collectors.joining(", ")));
            output.append(")\n");
            for (MirBasicBlock block : function.blocks()) {
                output.append(block.label()).append(":\n");
                for (MirInstruction instruction : block.instructions()) {
                    output.append("    ").append(instruction.opcode().name().toLowerCase()).append(' ');
                    output.append(instruction.operands().stream().map(MirPrinter::format)
                            .collect(Collectors.joining(", ")));
                    output.append('\n');
                }
            }
        }
        return output.toString();
    }

    private static String format(MirOperand operand) {
        if (operand instanceof RegisterRef register) {
            return register.format();
        }
        if (operand instanceof MirMemRef memory) {
            return memory.offset() + "(" + memory.base().format() + ")";
        }
        if (operand instanceof MirImmediate immediate) {
            return Integer.toString(immediate.value());
        }
        return ((MirLabel) operand).name();
    }
}
