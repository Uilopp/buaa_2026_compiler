package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsAssembly;
import opt.mips.model.MipsInstruction;

import java.util.List;

// 局部窥孔优化 每条规则只检查相邻指令或直接后继标签
public final class MipsPeepholePass implements OptPass<String> {
    @Override
    public String name() {
        return "MIPS 窥孔优化";
    }

    @Override
    public String run(String input, OptConfig config) {
        List<String> lines = MipsAssembly.lines(input);
        boolean changed = true;
        int rounds = 0;
        while (changed && rounds++ < 10) {
            changed = simplify(lines);
        }
        return MipsAssembly.text(lines);
    }

    private boolean simplify(List<String> lines) {
        boolean changed = false;
        for (int i = 0; i < lines.size(); i++) {
            var parsed = MipsInstruction.parse(lines.get(i));
            if (parsed.isEmpty()) {
                continue;
            }
            MipsInstruction instruction = parsed.get();
            String op = instruction.opcode();
            List<String> args = instruction.operands();

            if (op.equals("move") && args.get(0).equals(args.get(1))) {
                lines.remove(i--);
                changed = true;
                continue;
            }
            if ((op.equals("addu") || op.equals("subu")) && args.size() == 3) {
                if (args.get(2).equals("$zero")) {
                    instruction = new MipsInstruction("move", List.of(args.get(0), args.get(1)));
                    lines.set(i, instruction.format());
                    changed = true;
                } else if (op.equals("addu") && args.get(1).equals("$zero")) {
                    instruction = new MipsInstruction("move", List.of(args.get(0), args.get(2)));
                    lines.set(i, instruction.format());
                    changed = true;
                }
            }
            if (instruction.opcode().equals("sll") && instruction.operands().get(2).equals("0")) {
                lines.set(i, new MipsInstruction("move",
                        List.of(instruction.operands().get(0), instruction.operands().get(1))).format());
                changed = true;
                continue;
            }

            if (i + 1 < lines.size()) {
                var nextParsed = MipsInstruction.parse(lines.get(i + 1));
                if (nextParsed.isPresent()) {
                    MipsInstruction next = nextParsed.get();
                    String nextOp = next.opcode();
                    if (instruction.opcode().equals("sw") && nextOp.equals("lw")
                            && sameAddress(instruction, next)) {
                        replaceLoadWithMove(lines, i + 1,
                                instruction.operands().get(0), next.operands().get(0));
                        changed = true;
                        continue;
                    }
                    if (instruction.opcode().equals("lw") && nextOp.equals("lw")
                            && sameAddress(instruction, next)) {
                        replaceLoadWithMove(lines, i + 1,
                                instruction.operands().get(0), next.operands().get(0));
                        changed = true;
                        continue;
                    }
                    if (instruction.opcode().equals("li") && nextOp.equals("li")
                            && instruction.operands().equals(next.operands())) {
                        lines.remove(i + 1);
                        i--;
                        changed = true;
                        continue;
                    }
                    if ((instruction.opcode().equals("bne") || instruction.opcode().equals("beq"))
                            && nextOp.equals("j")) {
                        String trueTarget = instruction.operands().get(2);
                        String falseTarget = next.operands().get(0);
                        String fallthrough = nextNonEmpty(lines, i + 2);
                        if (fallthrough != null && fallthrough.equals(falseTarget + ":")) {
                            lines.remove(i + 1);
                            i--;
                            changed = true;
                            continue;
                        }
                        if (fallthrough != null && fallthrough.equals(trueTarget + ":")) {
                            String inverse = instruction.opcode().equals("bne") ? "beq" : "bne";
                            lines.set(i, new MipsInstruction(inverse, List.of(
                                    instruction.operands().get(0), instruction.operands().get(1), falseTarget)).format());
                            lines.remove(i + 1);
                            i--;
                            changed = true;
                            continue;
                        }
                    }
                }
            }

            if (instruction.opcode().equals("j")) {
                String target = instruction.operands().get(0);
                String nextLabel = nextNonEmpty(lines, i + 1);
                if (nextLabel != null && nextLabel.equals(target + ":")) {
                    lines.remove(i--);
                    changed = true;
                }
            }
        }
        return changed;
    }

    private void replaceLoadWithMove(List<String> lines, int index, String source, String target) {
        if (source.equals(target)) {
            lines.remove(index);
        } else {
            lines.set(index, new MipsInstruction("move", List.of(target, source)).format());
        }
    }

    private boolean sameAddress(MipsInstruction left, MipsInstruction right) {
        String leftAddress = left.directWordSlot();
        return leftAddress != null && leftAddress.equals(right.directWordSlot());
    }

    private String nextNonEmpty(List<String> lines, int start) {
        for (int i = start; i < lines.size(); i++) {
            if (!lines.get(i).isBlank()) {
                return lines.get(i).trim();
            }
        }
        return null;
    }
}
