package opt.mips.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

// 文本只出现在编译管线边界；内部 Pass 统一操作结构化模块
public final class MipsAssembly {
    private MipsAssembly() {
    }

    private record ParsedLine(String label, MipsInstruction instruction) {
        private static ParsedLine label(String value) {
            return new ParsedLine(value, null);
        }

        private static ParsedLine instruction(MipsInstruction value) {
            return new ParsedLine(null, value);
        }
    }

    public static List<String> lines(String input) {
        return new ArrayList<>(Arrays.asList(input.split("\\R")));
    }

    public static String text(List<String> lines) {
        return String.join("\n", lines) + "\n";
    }

    public static MipsModule parse(String input) {
        List<String> lines = lines(input);
        int text = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).trim().equals(".text")) {
                text = i;
                break;
            }
        }
        if (text < 0) {
            throw new IllegalArgumentException("MIPS 缺少 .text 段");
        }

        List<String> data = new ArrayList<>();
        for (int i = 0; i < text; i++) {
            if (!lines.get(i).isBlank()) {
                data.add(lines.get(i));
            }
        }

        List<ParsedLine> parsed = new ArrayList<>();
        for (int i = text + 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            if (isLabel(line)) {
                parsed.add(ParsedLine.label(labelName(line)));
            } else {
                parsed.add(ParsedLine.instruction(MipsInstruction.parse(line).orElseThrow(
                        () -> new IllegalArgumentException("无法解析 MIPS 指令: " + line))));
            }
        }

        List<Integer> starts = new ArrayList<>();
        for (int i = 0; i < parsed.size(); i++) {
            if (parsed.get(i).label() != null && hasPrologue(parsed, i)) {
                starts.add(i);
            }
        }
        List<MipsInstruction> prelude = new ArrayList<>();
        int firstFunction = starts.isEmpty() ? parsed.size() : starts.get(0);
        for (int i = 0; i < firstFunction; i++) {
            ParsedLine item = parsed.get(i);
            if (item.instruction() != null) {
                prelude.add(item.instruction());
            }
        }

        List<MipsFunction> functions = new ArrayList<>();
        for (int i = 0; i < starts.size(); i++) {
            int start = starts.get(i);
            int end = i + 1 < starts.size() ? starts.get(i + 1) : parsed.size();
            String name = parsed.get(start).label();
            List<MipsBasicBlock> blocks = new ArrayList<>();
            int blockStart = start;
            for (int current = start + 1; current <= end; current++) {
                if (current == end || parsed.get(current).label() != null) {
                    blocks.add(readBlock(parsed, blockStart, current));
                    blockStart = current;
                }
            }
            functions.add(new MipsFunction(name, blocks));
        }
        return new MipsModule(data, prelude, functions);
    }

    private static boolean hasPrologue(List<ParsedLine> parsed, int start) {
        for (int i = start + 1; i < parsed.size() && parsed.get(i).label() == null; i++) {
            MipsInstruction instruction = parsed.get(i).instruction();
            if (instruction.opcode().equals("move")
                    && instruction.operands().equals(List.of("$fp", "$sp"))) {
                return true;
            }
        }
        return false;
    }

    private static MipsBasicBlock readBlock(List<ParsedLine> parsed, int start, int end) {
        String label = parsed.get(start).label();
        if (label == null) {
            throw new IllegalArgumentException("函数体必须从标签开始");
        }
        List<MipsInstruction> instructions = new ArrayList<>();
        for (int i = start + 1; i < end; i++) {
            ParsedLine item = parsed.get(i);
            if (item.instruction() != null) {
                instructions.add(item.instruction());
            }
        }
        return new MipsBasicBlock(label, instructions);
    }

    public static String text(MipsModule module) {
        List<String> lines = new ArrayList<>(module.dataLines());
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
        return text(lines);
    }

    public static boolean isLabel(String raw) {
        return raw.trim().endsWith(":");
    }

    public static boolean isDirective(String raw) {
        return raw.trim().startsWith(".");
    }

    public static String labelName(String raw) {
        String line = raw.trim();
        return isLabel(line) ? line.substring(0, line.length() - 1) : "";
    }
}
