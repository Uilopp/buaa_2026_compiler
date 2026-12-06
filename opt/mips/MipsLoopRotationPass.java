package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsBasicBlock;
import opt.mips.model.MipsFunction;
import opt.mips.model.MipsInstruction;
import opt.mips.model.MipsModule;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

// 保持原有匹配顺序，每轮只旋转一个循环；结构化指令避免重复文本解析
public final class MipsLoopRotationPass implements OptPass<MipsModule> {
    @Override
    public String name() {
        return "MIPS 循环旋转与底部条件分支";
    }

    @Override
    public MipsModule run(MipsModule input, OptConfig config) {
        MipsModule result = input;
        while (true) {
            MipsModule rotated = rotateOnce(result);
            if (rotated == null) {
                return result;
            }
            result = rotated;
        }
    }

    private MipsModule rotateOnce(MipsModule input) {
        for (int functionIndex = 0; functionIndex < input.functions().size(); functionIndex++) {
            MipsFunction function = input.functions().get(functionIndex);
            MipsFunction rotated = rotateFunctionOnce(function);
            if (rotated != null) {
                return input.replaceFunction(functionIndex, rotated);
            }
        }
        return null;
    }

    private MipsFunction rotateFunctionOnce(MipsFunction function) {
        List<MipsBasicBlock> blocks = function.blocks();
        for (int headerIndex = 0; headerIndex < blocks.size(); headerIndex++) {
            MipsBasicBlock header = blocks.get(headerIndex);
            int jump = header.instructions().size() - 1;
            int condition = jump - 1;
            if (condition < 0) {
                continue;
            }
            MipsInstruction jumpInstruction = header.instructions().get(jump);
            MipsInstruction conditionInstruction = header.instructions().get(condition);
            if (!jumpInstruction.opcode().equals("j")
                    || !(conditionInstruction.opcode().equals("bne")
                    || conditionInstruction.opcode().equals("beq"))) {
                continue;
            }
            String falseTarget = jumpInstruction.operands().get(0);
            String trueTarget = conditionInstruction.operands().get(2);
            if (trueTarget.equals(falseTarget) || trueTarget.equals(header.label())
                    || falseTarget.equals(header.label())) {
                continue;
            }
            for (int latchIndex = headerIndex + 1; latchIndex < blocks.size(); latchIndex++) {
                MipsBasicBlock latch = blocks.get(latchIndex);
                int latchLast = latch.instructions().size() - 1;
                if (latchLast < 0 || !isJumpTo(latch.instructions().get(latchLast), header.label())) {
                    continue;
                }
                Set<String> predecessors = predecessors(blocks, header.label());
                if (predecessors.size() != 2 || !predecessors.contains(latch.label())) {
                    continue;
                }
                return rotate(blocks, headerIndex, latchIndex, condition);
            }
        }
        return null;
    }

    private MipsFunction rotate(List<MipsBasicBlock> blocks, int headerIndex,
                                int latchIndex, int condition) {
        MipsBasicBlock header = blocks.get(headerIndex);
        MipsBasicBlock latch = blocks.get(latchIndex);
        List<MipsInstruction> cloned = new ArrayList<>(header.instructions().subList(0, condition));
        cloned.add(header.instructions().get(condition));
        cloned.add(header.instructions().get(condition + 1));

        List<MipsInstruction> latchInstructions = new ArrayList<>(latch.instructions());
        latchInstructions.remove(latchInstructions.size() - 1);
        latchInstructions.addAll(cloned);
        List<MipsBasicBlock> result = new ArrayList<>(blocks);
        result.set(latchIndex, latch.withInstructions(latchInstructions));
        return new MipsFunction(blocks.get(0).label(), result);
    }

    private Set<String> predecessors(List<MipsBasicBlock> blocks, String target) {
        Set<String> result = new HashSet<>();
        for (MipsBasicBlock block : blocks) {
            for (MipsInstruction instruction : block.instructions()) {
                if ((instruction.opcode().equals("j") && instruction.operands().get(0).equals(target))
                        || ((instruction.opcode().equals("bne") || instruction.opcode().equals("beq"))
                        && instruction.operands().get(2).equals(target))) {
                    result.add(block.label());
                }
            }
        }
        return result;
    }

    private boolean isJumpTo(MipsInstruction instruction, String target) {
        return instruction.opcode().equals("j") && instruction.operands().get(0).equals(target);
    }
}
