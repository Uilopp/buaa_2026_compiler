package opt.mips;

import backend.mips.model.*;
import opt.OptPass;
import opt.mips.support.MipsCfg;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 基于共享 CFG 的栈槽活跃分析，删除不再被读取的虚拟寄存器存储。
public final class MipsDeadStoreEliminationPass implements OptPass<MipsModule, MipsPassContext> {
    @Override
    public String name() {
        return "MIPS 栈槽活跃分析与死存储删除";
    }

    @Override
    public MipsModule run(MipsModule input, MipsPassContext context) {
        List<MipsFunction> functions = new ArrayList<>();
        boolean changed = false;
        for (MipsFunction function : input.functions()) {
            MipsFunction next = eliminateFunction(function);
            changed |= next != function;
            functions.add(next);
        }
        return changed ? input.withFunctions(functions) : input;
    }

    private MipsFunction eliminateFunction(MipsFunction function) {
        List<MipsBasicBlock> blocks = function.blocks();
        if (blocks.isEmpty()) {
            return function;
        }
        MipsCfg cfg = new MipsCfg(function);
        Map<Integer, Map<Integer, Set<StackSlot>>> callSlots = findCallSlots(blocks);
        Map<Integer, Set<Integer>> removed = eliminate(blocks, cfg, callSlots);
        if (removed.values().stream().allMatch(Set::isEmpty)) {
            return function;
        }

        List<MipsBasicBlock> result = new ArrayList<>();
        for (int block = 0; block < blocks.size(); block++) {
            Set<Integer> blockRemoved = removed.getOrDefault(block, Set.of());
            List<MipsInstruction> instructions = new ArrayList<>();
            for (int i = 0; i < blocks.get(block).instructions().size(); i++) {
                if (!blockRemoved.contains(i)) {
                    instructions.add(blocks.get(block).instructions().get(i));
                }
            }
            result.add(blockRemoved.isEmpty()
                    ? blocks.get(block) : blocks.get(block).withInstructions(instructions));
        }
        return function.withBlocks(result);
    }

    private Map<Integer, Set<Integer>> eliminate(
            List<MipsBasicBlock> blocks, MipsCfg cfg,
            Map<Integer, Map<Integer, Set<StackSlot>>> callSlots) {
        Map<Integer, Set<StackSlot>> liveIn = new HashMap<>();
        Map<Integer, Set<StackSlot>> liveOut = new HashMap<>();
        for (int i = 0; i < blocks.size(); i++) {
            liveIn.put(i, new HashSet<>());
            liveOut.put(i, new HashSet<>());
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = blocks.size() - 1; i >= 0; i--) {
                Set<StackSlot> out = new HashSet<>();
                for (int successor : cfg.successors(i)) {
                    out.addAll(liveIn.get(successor));
                }
                Set<StackSlot> in = transfer(blocks.get(i), out,
                        callSlots.getOrDefault(i, Map.of()), null);
                if (!out.equals(liveOut.get(i)) || !in.equals(liveIn.get(i))) {
                    changed = true;
                    liveOut.put(i, out);
                    liveIn.put(i, in);
                }
            }
        }

        Map<Integer, Set<Integer>> removed = new HashMap<>();
        for (int i = 0; i < blocks.size(); i++) {
            Set<Integer> blockRemoved = new HashSet<>();
            transfer(blocks.get(i), liveOut.get(i), callSlots.getOrDefault(i, Map.of()), blockRemoved);
            removed.put(i, blockRemoved);
        }
        return removed;
    }

    private Map<Integer, Map<Integer, Set<StackSlot>>> findCallSlots(List<MipsBasicBlock> blocks) {
        Map<Integer, Map<Integer, Set<StackSlot>>> result = new HashMap<>();
        for (int block = 0; block < blocks.size(); block++) {
            Set<StackSlot> recentStores = new HashSet<>();
            Map<Integer, Set<StackSlot>> calls = new HashMap<>();
            List<MipsInstruction> instructions = blocks.get(block).instructions();
            for (int i = 0; i < instructions.size(); i++) {
                MipsInstruction instruction = instructions.get(i);
                if (instruction.opcode() == MipsOpcode.JAL) {
                    calls.put(i, Set.copyOf(recentStores));
                    recentStores.clear();
                }
                StackSlot slot = instruction.directWordSlot();
                if (slot != null && instruction.opcode() == MipsOpcode.SW) {
                    recentStores.add(slot);
                }
            }
            result.put(block, calls);
        }
        return result;
    }

    private Set<StackSlot> transfer(MipsBasicBlock block, Set<StackSlot> out,
                                    Map<Integer, Set<StackSlot>> callSlots, Set<Integer> removed) {
        Set<StackSlot> live = new HashSet<>(out);
        List<MipsInstruction> instructions = block.instructions();
        for (int i = instructions.size() - 1; i >= 0; i--) {
            MipsInstruction instruction = instructions.get(i);
            if (instruction.opcode() == MipsOpcode.JAL) {
                live.addAll(callSlots.getOrDefault(i, Set.of()));
                continue;
            }
            StackSlot slot = instruction.directWordSlot();
            if (slot == null) {
                continue;
            }
            if (instruction.opcode() == MipsOpcode.LW) {
                live.add(slot);
            } else if (instruction.opcode() == MipsOpcode.SW) {
                if (removed != null && !live.contains(slot)) {
                    removed.add(i);
                }
                live.remove(slot);
            }
        }
        return live;
    }
}
