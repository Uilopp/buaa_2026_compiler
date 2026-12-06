package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsAssembly;
import opt.mips.model.MipsInstruction;

import java.util.ArrayList;
import java.util.List;

// 对常量行程、单基本块的小循环做完全展开；所有条件无法证明时保持原循环
public final class MipsLoopUnrollPass implements OptPass<String> {
    private record Block(int start, int end, String label) {
    }

    private record Loop(Block header, Block latch, int condition, int jump,
                        int latchCondition, int latchJump, int testStart,
                        String slot, int initial, int bound) {
    }

    @Override
    public String name() {
        return "MIPS 常量行程小循环展开";
    }

    @Override
    public String run(String input, OptConfig config) {
        String result = input;
        while (true) {
            String expanded = expandOnce(result);
            if (expanded == null) {
                return result;
            }
            result = expanded;
        }
    }

    private String expandOnce(String input) {
        List<String> lines = MipsAssembly.lines(input);
        List<Block> blocks = findBlocks(lines);
        for (Block header : blocks) {
            int jump = lastInstruction(lines, header);
            int condition = previousInstruction(lines, header, jump);
            if (jump < 0 || condition < 0 || !isOpcode(lines, jump, "j")
                    || !isOpcode(lines, condition, "bne")) {
                continue;
            }
            String bodyLabel = operand(lines, condition, 2);
            String exitLabel = operand(lines, jump, 0);
            Block latch = blockOfLabel(blocks, bodyLabel);
            if (latch == null || latch.start() <= header.start()) {
                continue;
            }
            int latchJump = lastInstruction(lines, latch);
            int latchCondition = previousInstruction(lines, latch, latchJump);
            if (latchJump < 0 || latchCondition < 0 || !isOpcode(lines, latchCondition, "bne")
                    || !isOpcode(lines, latchJump, "j")
                    || !operand(lines, latchCondition, 2).equals(bodyLabel)
                    || !operand(lines, latchJump, 0).equals(exitLabel)) {
                continue;
            }
            int testSize = condition - header.start() - 1;
            int testStart = latchCondition - testSize;
            if (testSize <= 0 || testStart < latch.start() + 1
                    || !sameInstructions(lines, header.start() + 1, testStart, testSize)) {
                continue;
            }
            Loop loop = analyze(lines, header, latch, condition, jump,
                    latchCondition, latchJump, testStart);
            if (loop == null) {
                continue;
            }
            long trip = (long) loop.bound() - loop.initial();
            int bodySize = loop.testStart() - latch.start() - 1;
            if (trip < 0 || trip > 8 || bodySize <= 0 || bodySize > 12 || trip * bodySize > 64) {
                continue;
            }
            return expand(lines, loop, (int) trip, exitLabel);
        }
        return null;
    }

    private Loop analyze(List<String> lines, Block header, Block latch, int condition, int jump,
                         int latchCondition, int latchJump, int testStart) {
        int compare = -1;
        for (int i = condition - 1; i > header.start(); i--) {
            if (isOpcode(lines, i, "slt")) {
                compare = i;
                break;
            }
        }
        if (compare < 0) {
            return null;
        }
        String left = operand(lines, compare, 1);
        String right = operand(lines, compare, 2);
        String slot = null;
        Integer bound = null;
        for (int i = header.start() + 1; i < condition; i++) {
            var parsed = MipsInstruction.parse(lines.get(i));
            if (parsed.isEmpty()) {
                continue;
            }
            MipsInstruction instruction = parsed.get();
            if (instruction.opcode().equals("lw") && instruction.operands().get(0).equals(left)) {
                slot = instruction.directWordSlot();
            }
            if (instruction.opcode().equals("li") && instruction.operands().get(0).equals(right)) {
                bound = Integer.valueOf(instruction.operands().get(1));
            }
        }
        if (slot == null || bound == null || !hasUnitIncrement(lines, latch.start() + 1, testStart, slot)) {
            return null;
        }
        Integer initial = initialValue(lines, header.start(), slot);
        return initial == null ? null : new Loop(header, latch, condition, jump,
                latchCondition, latchJump, testStart, slot, initial, bound);
    }

    private boolean hasUnitIncrement(List<String> lines, int start, int end, String slot) {
        boolean found = false;
        for (int i = start; i < end; i++) {
            var parsed = MipsInstruction.parse(lines.get(i));
            if (parsed.isEmpty()) {
                continue;
            }
            MipsInstruction instruction = parsed.get();
            String direct = instruction.directWordSlot();
            if (instruction.opcode().equals("sw") && slot.equals(direct)) {
                if (found) {
                    return false;
                }
                int previous = i - 1;
                int load = i - 2;
                if (previous < start || load < start || !isOpcode(lines, previous, "addiu")
                        || !isOpcode(lines, load, "lw")
                        || !operand(lines, previous, 2).equals("1")
                        || !operand(lines, load, 0).equals(operand(lines, previous, 1))
                        || !slot.equals(MipsInstruction.parse(lines.get(load)).get().directWordSlot())
                        || !operand(lines, previous, 0).equals(instruction.operands().get(0))) {
                    return false;
                }
                found = true;
            }
            if (isControl(instruction)) {
                return false;
            }
        }
        return found;
    }

    private Integer initialValue(List<String> lines, int before, String slot) {
        int functionStart = 0;
        for (int i = before - 1; i >= 0; i--) {
            if (MipsAssembly.isLabel(lines.get(i)) && !MipsAssembly.labelName(lines.get(i)).contains("__")) {
                functionStart = i;
                break;
            }
        }
        for (int i = before - 1; i > functionStart; i--) {
            var store = MipsInstruction.parse(lines.get(i));
            if (store.isEmpty() || !store.get().opcode().equals("sw")
                    || !slot.equals(store.get().directWordSlot())) {
                continue;
            }
            var constant = MipsInstruction.parse(lines.get(i - 1));
            if (constant.isPresent() && constant.get().opcode().equals("li")
                    && constant.get().operands().get(0).equals(store.get().operands().get(0))) {
                return Integer.valueOf(constant.get().operands().get(1));
            }
            return null;
        }
        return null;
    }

    private String expand(List<String> lines, Loop loop, int trip, String exitLabel) {
        List<String> body = new ArrayList<>(lines.subList(loop.latch().start() + 1, loop.testStart()));
        List<String> result = new ArrayList<>();
        for (int i = 0; i < lines.size();) {
            if (i == loop.condition()) {
                result.add(new MipsInstruction("j", List.of(trip == 0 ? exitLabel
                        : loop.latch().label())).format());
                i = loop.jump() + 1;
                continue;
            }
            if (i == loop.latch().start() + 1) {
                if (trip > 0) {
                    for (int iteration = 0; iteration < trip; iteration++) {
                        result.addAll(body);
                    }
                    result.add(new MipsInstruction("j", List.of(exitLabel)).format());
                }
                i = loop.latch().end();
                continue;
            }
            result.add(lines.get(i++));
        }
        return MipsAssembly.text(result);
    }

    private boolean sameInstructions(List<String> lines, int left, int right, int size) {
        for (int i = 0; i < size; i++) {
            if (!lines.get(left + i).equals(lines.get(right + i))) {
                return false;
            }
        }
        return true;
    }

    private boolean isControl(MipsInstruction instruction) {
        String opcode = instruction.opcode();
        return opcode.equals("j") || opcode.equals("jr") || opcode.equals("bne") || opcode.equals("beq");
    }

    private boolean isOpcode(List<String> lines, int index, String opcode) {
        return index >= 0 && MipsInstruction.parse(lines.get(index))
                .filter(instruction -> instruction.opcode().equals(opcode)).isPresent();
    }

    private String operand(List<String> lines, int index, int operand) {
        return MipsInstruction.parse(lines.get(index)).get().operands().get(operand);
    }

    private Block blockOfLabel(List<Block> blocks, String label) {
        for (Block block : blocks) {
            if (block.label().equals(label)) {
                return block;
            }
        }
        return null;
    }

    private List<Block> findBlocks(List<String> lines) {
        List<Block> result = new ArrayList<>();
        List<Integer> labels = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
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
        for (int i = block.end - 1; i > block.start; i--) {
            if (MipsInstruction.parse(lines.get(i)).isPresent()) {
                return i;
            }
        }
        return -1;
    }

    private int previousInstruction(List<String> lines, Block block, int before) {
        for (int i = before - 1; i > block.start; i--) {
            if (MipsInstruction.parse(lines.get(i)).isPresent()) {
                return i;
            }
        }
        return -1;
    }
}
