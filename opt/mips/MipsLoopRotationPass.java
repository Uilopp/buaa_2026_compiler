package opt.mips;

import backend.mips.model.LabelRef;
import backend.mips.model.MipsBasicBlock;
import backend.mips.model.MipsFunction;
import backend.mips.model.MipsInstruction;
import backend.mips.model.MipsModule;
import backend.mips.model.MipsOpcode;
import opt.OptPass;
import opt.mips.support.MipsCfg;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// 将循环头的可重复判断复制到唯一回边，正常迭代直接跳回循环体，只在退出时执行跳转。
public final class MipsLoopRotationPass implements OptPass<MipsModule, MipsPassContext> {
    @Override
    public String name() {
        return "MIPS 循环旋转与底部条件分支";
    }

    @Override
    public MipsModule run(MipsModule input, MipsPassContext context) {
        List<MipsFunction> functions = new ArrayList<>();
        boolean changed = false;
        for (MipsFunction function : input.functions()) {
            MipsFunction next = rotate(function);
            changed |= next != function;
            functions.add(next);
        }
        return changed ? input.withFunctions(functions) : input;
    }

    private MipsFunction rotate(MipsFunction function) {
        MipsCfg cfg = new MipsCfg(function);
        // 先处理内层循环。图只在开始时取一次，刚生成的底部测试不会在同一遍中再次旋转。
        List<MipsCfg.Loop> loops = new ArrayList<>(cfg.naturalLoops());
        loops.sort((left, right) -> Integer.compare(left.blocks().size(), right.blocks().size()));
        if (loops.isEmpty()) {
            return function;
        }

        List<MipsBasicBlock> blocks = new ArrayList<>(function.blocks());
        Map<String, Integer> indices = new HashMap<>();
        for (int i = 0; i < blocks.size(); i++) {
            indices.put(blocks.get(i).label(), i);
        }
        boolean changed = false;
        for (MipsCfg.Loop loop : loops) {
            changed |= rotateLoop(blocks, loop, indices);
        }
        return changed ? function.withBlocks(blocks) : function;
    }

    private boolean rotateLoop(List<MipsBasicBlock> blocks, MipsCfg.Loop loop,
                               Map<String, Integer> indices) {
        if (loop.latches().size() != 1) {
            return false;
        }
        int headerIndex = loop.header();
        int latchIndex = loop.latches().iterator().next();
        if (headerIndex == latchIndex || latchIndex < 0 || latchIndex >= blocks.size()) {
            return false;
        }
        MipsBasicBlock header = blocks.get(headerIndex);
        MipsBasicBlock latch = blocks.get(latchIndex);
        if (header.instructions().isEmpty() || latch.instructions().isEmpty()) {
            return false;
        }
        int branchIndex = header.instructions().size() - 1;
        String exitLabel = null;
        MipsInstruction branch = header.instructions().get(branchIndex);
        if (branch.opcode() == MipsOpcode.J && branchIndex > 0) {
            // 生成器在循环退出路径不按物理顺序排列时，会显式发出退出跳转。
            exitLabel = branch.label(0).name();
            branchIndex--;
            branch = header.instructions().get(branchIndex);
        }
        MipsInstruction backedge = latch.instructions().get(latch.instructions().size() - 1);
        if (!branch.isBranch() || backedge.opcode() != MipsOpcode.J
                || !backedge.label(0).name().equals(header.label())) {
            return false;
        }

        for (int i = 0; i < branchIndex; i++) {
            MipsInstruction instruction = header.instructions().get(i);
            if (instruction.isControlBoundary()
                    || instruction.frameRole() != MipsInstruction.FrameRole.NONE) {
                return false;
            }
        }
        if (branch.frameRole() != MipsInstruction.FrameRole.NONE) {
            return false;
        }

        Integer takenIndex = indices.get(branch.branchTarget().name());
        if (exitLabel == null) {
            if (headerIndex + 1 < blocks.size()) {
                exitLabel = blocks.get(headerIndex + 1).label();
            }
        }
        Integer exitIndex = exitLabel == null ? null : indices.get(exitLabel);
        if (takenIndex == null || exitIndex == null || takenIndex.equals(exitIndex)
                || takenIndex.equals(headerIndex)
                || !loop.blocks().contains(takenIndex)
                || loop.blocks().contains(exitIndex)) {
            return false;
        }

        List<MipsInstruction> latchInstructions = new ArrayList<>(latch.instructions());
        latchInstructions.remove(latchInstructions.size() - 1);
        for (int i = 0; i <= branchIndex; i++) {
            MipsInstruction instruction = header.instructions().get(i);
            latchInstructions.add(new MipsInstruction(
                    instruction.opcode(), instruction.operands(), instruction.frameRole()));
        }
        // taken 分支在正常迭代直接回到循环体；只在最后一次判断失败时执行退出跳转。
        latchInstructions.add(MipsInstruction.of(MipsOpcode.J, new LabelRef(exitLabel)));
        blocks.set(latchIndex, latch.withInstructions(latchInstructions));
        return true;
    }
}
