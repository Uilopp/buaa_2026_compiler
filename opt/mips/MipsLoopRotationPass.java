package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsAssembly;
import opt.mips.model.MipsInstruction;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

// Phi lowering 后的机器级循环旋转：复制循环头测试到唯一回跳边，保持虚拟寄存器更新语义
public final class MipsLoopRotationPass implements OptPass<String> {
    private record Block(int start, int end, String label) {
    }

    @Override
    public String name() {
        return "MIPS 循环旋转与底部条件分支";
    }

    @Override
    public String run(String input, OptConfig config) {
        String result = input;
        while (true) {
            String rotated = rotateOnce(result);
            if (rotated == null) {
                return result;
            }
            result = rotated;
        }
    }

    private String rotateOnce(String input) {
        List<String> lines = MipsAssembly.lines(input);
        List<Block> blocks = findBlocks(lines);
        for (Block header : blocks) {
            int last = lastInstruction(lines, header);
            if (last < 0) {
                continue;
            }
            int previous = previousInstruction(lines, header, last);
            var jump = last < 0 ? null : MipsInstruction.parse(lines.get(last));
            var condition = previous < 0 ? null : MipsInstruction.parse(lines.get(previous));
            if (jump == null || jump.isEmpty() || !jump.get().opcode().equals("j")
                    || condition == null || condition.isEmpty()
                    || !(condition.get().opcode().equals("bne") || condition.get().opcode().equals("beq"))) {
                continue;
            }
            String falseTarget = jump.get().operands().get(0);
            String trueTarget = condition.get().operands().get(2);
            if (trueTarget.equals(falseTarget) || trueTarget.equals(header.label())
                    || falseTarget.equals(header.label())) {
                continue;
            }
            for (Block latch : blocks) {
                if (latch.start() <= header.start()) {
                    continue;
                }
                int latchLast = lastInstruction(lines, latch);
                if (latchLast < 0 || !isJumpTo(lines, latchLast, header.label())) {
                    continue;
                }
                Set<String> predecessors = predecessors(lines, blocks, header.label());
                if (predecessors.size() != 2 || !predecessors.contains(latch.label())) {
                    continue;
                }
                return rotate(lines, header, latch, previous, last, latchLast);
            }
        }
        return null;
    }

    private String rotate(List<String> lines, Block header, Block latch,
                          int condition, int jump, int latchLast) {
        List<String> cloned = new ArrayList<>();
        for (int i = header.start() + 1; i < condition; i++) {
            cloned.add(lines.get(i));
        }
        List<String> result = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (i == latchLast) {
                result.addAll(cloned);
                result.add(lines.get(condition));
                result.add(lines.get(jump));
            } else {
                result.add(lines.get(i));
            }
        }
        return MipsAssembly.text(result);
    }

    private Set<String> predecessors(List<String> lines, List<Block> blocks, String target) {
        Set<String> result = new HashSet<>();
        for (Block block : blocks) {
            for (int i = block.start() + 1; i < block.end(); i++) {
                var parsed = MipsInstruction.parse(lines.get(i));
                if (parsed.isEmpty()) {
                    continue;
                }
                MipsInstruction instruction = parsed.get();
                if ((instruction.opcode().equals("j") && instruction.operands().get(0).equals(target))
                        || ((instruction.opcode().equals("bne") || instruction.opcode().equals("beq"))
                        && instruction.operands().get(2).equals(target))) {
                    result.add(block.label());
                }
            }
        }
        return result;
    }

    private boolean isJumpTo(List<String> lines, int index, String target) {
        return MipsInstruction.parse(lines.get(index))
                .filter(instruction -> instruction.opcode().equals("j")
                        && instruction.operands().get(0).equals(target)).isPresent();
    }

    private List<Block> findBlocks(List<String> lines) {
        List<Block> result = new ArrayList<>();
        int text = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).trim().equals(".text")) {
                text = i;
                break;
            }
        }
        if (text < 0) {
            return result;
        }
        List<Integer> labels = new ArrayList<>();
        for (int i = text + 1; i < lines.size(); i++) {
            if (MipsAssembly.isLabel(lines.get(i))) {
                labels.add(i);
            }
        }
        for (int i = 0; i < labels.size(); i++) {
            int start = labels.get(i);
            int end = i + 1 < labels.size() ? labels.get(i + 1) : lines.size();
            result.add(new Block(start, end, MipsAssembly.labelName(lines.get(start))));
        }
        return result;
    }

    private int lastInstruction(List<String> lines, Block block) {
        for (int i = block.end() - 1; i > block.start(); i--) {
            if (MipsInstruction.parse(lines.get(i)).isPresent()) {
                return i;
            }
        }
        return -1;
    }

    private int previousInstruction(List<String> lines, Block block, int before) {
        for (int i = before - 1; i > block.start(); i--) {
            if (MipsInstruction.parse(lines.get(i)).isPresent()) {
                return i;
            }
        }
        return -1;
    }
}
