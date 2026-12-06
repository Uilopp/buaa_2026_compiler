package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsBasicBlock;
import opt.mips.model.MipsFunction;
import opt.mips.model.MipsInstruction;
import opt.mips.model.MipsModule;

import java.util.ArrayList;
import java.util.List;

// 对常量行程、单基本块的小循环做完全展开；所有条件无法证明时保持原循环
public final class MipsLoopUnrollPass implements OptPass<MipsModule> {
    private record Loop(int header, int latch, int condition, int jump,
                        int latchCondition, int latchJump, int testStart,
                        String slot, int initial, int bound) {
    }

    @Override
    public String name() {
        return "MIPS 常量行程小循环展开";
    }

    @Override
    public MipsModule run(MipsModule input, OptConfig config) {
        MipsModule result = input;
        while (true) {
            MipsModule expanded = expandOnce(result);
            if (expanded == null) {
                return result;
            }
            result = expanded;
        }
    }

    private MipsModule expandOnce(MipsModule input) {
        for (int functionIndex = 0; functionIndex < input.functions().size(); functionIndex++) {
            MipsFunction function = input.functions().get(functionIndex);
            MipsFunction expanded = expandFunctionOnce(function);
            if (expanded != null) {
                return input.replaceFunction(functionIndex, expanded);
            }
        }
        return null;
    }

    private MipsFunction expandFunctionOnce(MipsFunction function) {
        List<MipsBasicBlock> blocks = function.blocks();
        for (int headerIndex = 0; headerIndex < blocks.size(); headerIndex++) {
            List<MipsInstruction> header = blocks.get(headerIndex).instructions();
            int jump = header.size() - 1;
            int condition = jump - 1;
            if (condition < 0 || !isOpcode(header, jump, "j") || !isOpcode(header, condition, "bne")) {
                continue;
            }
            String bodyLabel = header.get(condition).operands().get(2);
            String exitLabel = header.get(jump).operands().get(0);
            int latchIndex = blockOfLabel(blocks, bodyLabel);
            if (latchIndex <= headerIndex) {
                continue;
            }
            List<MipsInstruction> latch = blocks.get(latchIndex).instructions();
            int latchJump = latch.size() - 1;
            int latchCondition = latchJump - 1;
            if (latchCondition < 0 || !isOpcode(latch, latchCondition, "bne")
                    || !isOpcode(latch, latchJump, "j")
                    || !latch.get(latchCondition).operands().get(2).equals(bodyLabel)
                    || !latch.get(latchJump).operands().get(0).equals(exitLabel)) {
                continue;
            }
            int testSize = condition;
            int testStart = latchCondition - testSize;
            if (testSize <= 0 || testStart < 0
                    || !sameInstructions(header, 0, latch, testStart, testSize)) {
                continue;
            }
            Loop loop = analyze(function, headerIndex, latchIndex, condition, jump,
                    latchCondition, latchJump, testStart);
            if (loop == null) {
                continue;
            }
            long trip = (long) loop.bound() - loop.initial();
            int bodySize = loop.testStart();
            if (trip < 0 || trip > 8 || bodySize <= 0 || bodySize > 12 || trip * bodySize > 64) {
                continue;
            }
            return expand(function, loop, (int) trip, exitLabel);
        }
        return null;
    }

    private Loop analyze(MipsFunction function, int headerIndex, int latchIndex,
                         int condition, int jump, int latchCondition, int latchJump, int testStart) {
        List<MipsInstruction> header = function.blocks().get(headerIndex).instructions();
        List<MipsInstruction> latch = function.blocks().get(latchIndex).instructions();
        int compare = -1;
        for (int i = condition - 1; i >= 0; i--) {
            if (header.get(i).opcode().equals("slt")) {
                compare = i;
                break;
            }
        }
        if (compare < 0) {
            return null;
        }
        String left = header.get(compare).operands().get(1);
        String right = header.get(compare).operands().get(2);
        String slot = null;
        Integer bound = null;
        for (int i = 0; i < condition; i++) {
            MipsInstruction instruction = header.get(i);
            if (instruction.opcode().equals("lw") && instruction.operands().get(0).equals(left)) {
                slot = instruction.directWordSlot();
            }
            if (instruction.opcode().equals("li") && instruction.operands().get(0).equals(right)) {
                bound = Integer.valueOf(instruction.operands().get(1));
            }
        }
        if (slot == null || bound == null || !hasUnitIncrement(latch, 0, testStart, slot)) {
            return null;
        }
        Integer initial = initialValue(function, headerIndex, slot);
        return initial == null ? null : new Loop(headerIndex, latchIndex, condition, jump,
                latchCondition, latchJump, testStart, slot, initial, bound);
    }

    private boolean hasUnitIncrement(List<MipsInstruction> instructions, int start, int end, String slot) {
        boolean found = false;
        for (int i = start; i < end; i++) {
            MipsInstruction instruction = instructions.get(i);
            String direct = instruction.directWordSlot();
            if (instruction.opcode().equals("sw") && slot.equals(direct)) {
                if (found) {
                    return false;
                }
                int previous = i - 1;
                int load = i - 2;
                if (previous < start || load < start || !isOpcode(instructions, previous, "addiu")
                        || !isOpcode(instructions, load, "lw")
                        || !instructions.get(previous).operands().get(2).equals("1")
                        || !instructions.get(load).operands().get(0)
                        .equals(instructions.get(previous).operands().get(1))
                        || !slot.equals(instructions.get(load).directWordSlot())
                        || !instructions.get(previous).operands().get(0)
                        .equals(instruction.operands().get(0))) {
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

    private Integer initialValue(MipsFunction function, int headerIndex, String slot) {
        List<MipsInstruction> before = new ArrayList<>();
        for (int i = 0; i < headerIndex; i++) {
            before.addAll(function.blocks().get(i).instructions());
        }
        for (int i = before.size() - 1; i >= 0; i--) {
            MipsInstruction store = before.get(i);
            if (!store.opcode().equals("sw") || !slot.equals(store.directWordSlot())) {
                continue;
            }
            if (i > 0) {
                MipsInstruction constant = before.get(i - 1);
                if (constant.opcode().equals("li")
                        && constant.operands().get(0).equals(store.operands().get(0))) {
                    return Integer.valueOf(constant.operands().get(1));
                }
            }
            return null;
        }
        return null;
    }

    private MipsFunction expand(MipsFunction function, Loop loop, int trip, String exitLabel) {
        List<MipsBasicBlock> result = new ArrayList<>();
        List<MipsInstruction> body = function.blocks().get(loop.latch()).instructions()
                .subList(0, loop.testStart());
        for (int blockIndex = 0; blockIndex < function.blocks().size(); blockIndex++) {
            MipsBasicBlock block = function.blocks().get(blockIndex);
            if (blockIndex == loop.header()) {
                List<MipsInstruction> instructions = new ArrayList<>(
                        block.instructions().subList(0, loop.condition()));
                instructions.add(new MipsInstruction("j", List.of(trip == 0 ? exitLabel
                        : function.blocks().get(loop.latch()).label())));
                result.add(block.withInstructions(instructions));
            } else if (blockIndex == loop.latch()) {
                List<MipsInstruction> instructions = new ArrayList<>();
                if (trip > 0) {
                    for (int iteration = 0; iteration < trip; iteration++) {
                        instructions.addAll(body);
                    }
                    instructions.add(new MipsInstruction("j", List.of(exitLabel)));
                }
                result.add(block.withInstructions(instructions));
            } else {
                result.add(block);
            }
        }
        return function.withBlocks(result);
    }

    private boolean sameInstructions(List<MipsInstruction> left, int leftStart,
                                     List<MipsInstruction> right, int rightStart, int size) {
        for (int i = 0; i < size; i++) {
            if (!left.get(leftStart + i).equals(right.get(rightStart + i))) {
                return false;
            }
        }
        return true;
    }

    private boolean isControl(MipsInstruction instruction) {
        String opcode = instruction.opcode();
        return opcode.equals("j") || opcode.equals("jr") || opcode.equals("bne") || opcode.equals("beq");
    }

    private boolean isOpcode(List<MipsInstruction> instructions, int index, String opcode) {
        return index >= 0 && index < instructions.size() && instructions.get(index).opcode().equals(opcode);
    }

    private int blockOfLabel(List<MipsBasicBlock> blocks, String label) {
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i).label().equals(label)) {
                return i;
            }
        }
        return -1;
    }
}
