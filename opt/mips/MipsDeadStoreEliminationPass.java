package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsBasicBlock;
import opt.mips.model.MipsFunction;
import opt.mips.model.MipsInstruction;
import opt.mips.model.MipsModule;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 基于结构化 CFG 的栈槽活跃分析，删除不再被读取的虚拟寄存器存储
public final class MipsDeadStoreEliminationPass implements OptPass<MipsModule> {
    @Override
    public String name() {
        return "MIPS 栈槽活跃分析与死存储删除";
    }

    @Override
    public MipsModule run(MipsModule input, OptConfig config) {
        List<MipsFunction> functions = new ArrayList<>();
        for (MipsFunction function : input.functions()) {
            functions.add(eliminateFunction(function));
        }
        return input.withFunctions(functions);
    }

    private MipsFunction eliminateFunction(MipsFunction function) {
        List<MipsBasicBlock> blocks = function.blocks();
        if (blocks.isEmpty()) {
            return function;
        }
        List<List<Integer>> successors = findSuccessors(blocks);
        Map<Integer, Map<Integer, Set<String>>> callSlots = findCallSlots(blocks);
        Map<Integer, Set<Integer>> removed = eliminate(blocks, successors, callSlots);

        List<MipsBasicBlock> result = new ArrayList<>();
        for (int block = 0; block < blocks.size(); block++) {
            Set<Integer> blockRemoved = removed.getOrDefault(block, Set.of());
            List<MipsInstruction> instructions = new ArrayList<>();
            for (int i = 0; i < blocks.get(block).instructions().size(); i++) {
                if (!blockRemoved.contains(i)) {
                    instructions.add(blocks.get(block).instructions().get(i));
                }
            }
            result.add(blocks.get(block).withInstructions(instructions));
        }
        return function.withBlocks(result);
    }

    private Map<Integer, Set<Integer>> eliminate(
            List<MipsBasicBlock> blocks, List<List<Integer>> successors,
            Map<Integer, Map<Integer, Set<String>>> callSlots) {
        Map<Integer, Set<String>> liveIn = new HashMap<>();
        Map<Integer, Set<String>> liveOut = new HashMap<>();
        for (int i = 0; i < blocks.size(); i++) {
            liveIn.put(i, new HashSet<>());
            liveOut.put(i, new HashSet<>());
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = blocks.size() - 1; i >= 0; i--) {
                Set<String> out = new HashSet<>();
                for (int successor : successors.get(i)) {
                    out.addAll(liveIn.get(successor));
                }
                Set<String> in = transfer(blocks.get(i), out,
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

    private Map<Integer, Map<Integer, Set<String>>> findCallSlots(List<MipsBasicBlock> blocks) {
        Map<Integer, Map<Integer, Set<String>>> result = new HashMap<>();
        for (int block = 0; block < blocks.size(); block++) {
            Set<String> recentStores = new HashSet<>();
            Map<Integer, Set<String>> calls = new HashMap<>();
            List<MipsInstruction> instructions = blocks.get(block).instructions();
            for (int i = 0; i < instructions.size(); i++) {
                MipsInstruction instruction = instructions.get(i);
                if (instruction.opcode().equals("jal")) {
                    calls.put(i, Set.copyOf(recentStores));
                    recentStores.clear();
                }
                String slot = instruction.directWordSlot();
                if (slot != null && instruction.opcode().equals("sw")) {
                    recentStores.add(slot);
                }
            }
            result.put(block, calls);
        }
        return result;
    }

    private Set<String> transfer(MipsBasicBlock block, Set<String> out,
                                 Map<Integer, Set<String>> callSlots, Set<Integer> removed) {
        Set<String> live = new HashSet<>(out);
        List<MipsInstruction> instructions = block.instructions();
        for (int i = instructions.size() - 1; i >= 0; i--) {
            MipsInstruction instruction = instructions.get(i);
            if (instruction.opcode().equals("jal")) {
                live.addAll(callSlots.getOrDefault(i, Set.of()));
                continue;
            }
            String slot = instruction.directWordSlot();
            if (slot == null) {
                continue;
            }
            if (instruction.opcode().equals("lw")) {
                live.add(slot);
            } else if (instruction.opcode().equals("sw")) {
                if (removed != null && !live.contains(slot)) {
                    removed.add(i);
                }
                live.remove(slot);
            }
        }
        return live;
    }

    private List<List<Integer>> findSuccessors(List<MipsBasicBlock> blocks) {
        Map<String, Integer> indices = new HashMap<>();
        List<List<Integer>> result = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            indices.put(blocks.get(i).label(), i);
            result.add(new ArrayList<>());
        }
        for (int i = 0; i < blocks.size(); i++) {
            List<MipsInstruction> instructions = blocks.get(i).instructions();
            for (MipsInstruction instruction : instructions) {
                if (instruction.opcode().equals("bne") || instruction.opcode().equals("beq")) {
                    addSuccessor(result.get(i), indices, instruction.operands().get(2));
                }
            }
            if (instructions.isEmpty()) {
                if (i + 1 < blocks.size()) {
                    result.get(i).add(i + 1);
                }
                continue;
            }
            MipsInstruction last = instructions.get(instructions.size() - 1);
            if (last.opcode().equals("jr")) {
                continue;
            }
            if (last.opcode().equals("j")) {
                addSuccessor(result.get(i), indices, last.operands().get(0));
            } else if (i + 1 < blocks.size()) {
                result.get(i).add(i + 1);
            }
        }
        return result;
    }

    private void addSuccessor(List<Integer> successors, Map<String, Integer> indices, String target) {
        Integer successor = indices.get(target);
        if (successor != null && !successors.contains(successor)) {
            successors.add(successor);
        }
    }
}
