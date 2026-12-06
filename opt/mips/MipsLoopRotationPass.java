package opt.mips;

import backend.mips.model.*;
import opt.OptConfig;
import opt.OptPass;
import opt.mips.support.MipsCfg;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 保持原有匹配顺序，每轮只旋转一个循环。
public final class MipsLoopRotationPass implements OptPass<MipsModule> {
    private final Map<MipsFunction, MipsCfg> cfgCache = new IdentityHashMap<>();

    @Override
    public String name() {
        return "MIPS 循环旋转与底部条件分支";
    }

    @Override
    public MipsModule run(MipsModule input, OptConfig config) {
        cfgCache.clear();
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
                cfgCache.remove(function);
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
            if (jumpInstruction.opcode() != MipsOpcode.J || !conditionInstruction.isBranch()) {
                continue;
            }
            String falseTarget = jumpInstruction.label(0).name();
            String trueTarget = conditionInstruction.label(2).name();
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
                Set<String> predecessors = cfgFor(function)
                        .explicitPredecessorLabels(header.label());
                if (predecessors.size() != 2 || !predecessors.contains(latch.label())) {
                    continue;
                }
                return rotate(function, headerIndex, latchIndex, condition);
            }
        }
        return null;
    }

    private MipsCfg cfgFor(MipsFunction function) {
        return cfgCache.computeIfAbsent(function, MipsCfg::new);
    }

    private MipsFunction rotate(MipsFunction function, int headerIndex,
                                int latchIndex, int condition) {
        List<MipsBasicBlock> blocks = function.blocks();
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
        return function.withBlocks(result);
    }

    private boolean isJumpTo(MipsInstruction instruction, String target) {
        return instruction.opcode() == MipsOpcode.J && instruction.label(0).name().equals(target);
    }
}
