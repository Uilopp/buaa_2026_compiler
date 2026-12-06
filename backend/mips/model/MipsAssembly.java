package backend.mips.model;

import backend.mips.MipsPrinter;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 外部汇编兼容入口；生产编译管线不经过文本解析。
public final class MipsAssembly {
    private static final Pattern MEMORY = Pattern.compile("(-?\\d+)\\((\\$[A-Za-z0-9]+)\\)");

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

    public static MipsInstruction parseInstruction(String raw) {
        String line = raw.trim();
        String[] parts = line.split("\\s+", 2);
        MipsOpcode opcode = MipsOpcode.fromText(parts[0]);
        List<MipsOperand> operands = parts.length < 2 ? List.of()
                : java.util.Arrays.stream(parts[1].split(","))
                        .map(String::trim).map(MipsAssembly::parseOperand).toList();
        MipsInstruction instruction = new MipsInstruction(opcode, operands);
        if (opcode == MipsOpcode.MOVE && operands.equals(List.of(Reg.FP, Reg.SP))) {
            return instruction.withFrameRole(MipsInstruction.FrameRole.PROLOGUE);
        }
        if (opcode == MipsOpcode.MOVE && operands.equals(List.of(Reg.SP, Reg.FP))) {
            return instruction.withFrameRole(MipsInstruction.FrameRole.EPILOGUE);
        }
        return instruction;
    }

    private static MipsOperand parseOperand(String token) {
        if (token.startsWith("$")) {
            return new Reg(token);
        }
        Matcher memory = MEMORY.matcher(token);
        if (memory.matches()) {
            return new MemRef(new Reg(memory.group(2)), Integer.parseInt(memory.group(1)));
        }
        try {
            return new Imm(Integer.decode(token));
        } catch (NumberFormatException ignored) {
            return new LabelRef(token);
        }
    }

    public static MipsModule parse(String input) {
        List<String> lines = new ArrayList<>(List.of(input.split("\\R")));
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

        List<MipsData> data = new ArrayList<>();
        for (int i = 0; i < text; i++) {
            String line = lines.get(i).trim();
            if (!line.isEmpty() && !line.equals(".data")) {
                data.add(MipsData.parse(line));
            }
        }

        List<ParsedLine> parsed = new ArrayList<>();
        for (int i = text + 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.endsWith(":")) {
                parsed.add(ParsedLine.label(line.substring(0, line.length() - 1)));
            } else {
                parsed.add(ParsedLine.instruction(parseInstruction(line)));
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
            functions.add(new MipsFunction(name, blocks, FrameInfo.infer(blocks)));
        }
        return new MipsModule(data, prelude, functions);
    }

    private static boolean hasPrologue(List<ParsedLine> parsed, int start) {
        for (int i = start + 1; i < parsed.size() && parsed.get(i).label() == null; i++) {
            if (parsed.get(i).instruction().frameRole() == MipsInstruction.FrameRole.PROLOGUE) {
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
        return new MipsPrinter().print(module);
    }
}
