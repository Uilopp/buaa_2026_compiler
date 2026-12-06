package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsAssembly;
import opt.mips.model.MipsInstruction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 基于 CFG 的栈槽活跃分析 删除不再被读取的虚拟寄存器存储
public final class MipsDeadStoreEliminationPass implements OptPass<String> {
    private static final class Block {
        private final int start;
        private final int end;
        private final List<Integer> successors = new ArrayList<>();

        private Block(int start, int end) {
            this.start = start;
            this.end = end;
        }
    }

    @Override
    public String name() {
        return "MIPS 栈槽活跃分析与死存储删除";
    }

    @Override
    public String run(String input, OptConfig config) {
        List<String> lines = MipsAssembly.lines(input);
        List<Block> blocks = findBlocks(lines);
        if (blocks.isEmpty()) {
            return input;
        }
        Set<Integer> removed = eliminate(lines, blocks);
        List<String> result = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (!removed.contains(i)) {
                result.add(lines.get(i));
            }
        }
        return MipsAssembly.text(result);
    }

    private Set<Integer> eliminate(List<String> lines, List<Block> blocks) {
        Map<Integer, Set<String>> callSlots = findCallSlots(lines, blocks);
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
                Block block = blocks.get(i);
                Set<String> out = new HashSet<>();
                for (int successor : block.successors) {
                    out.addAll(liveIn.get(successor));
                }
                Set<String> in = transfer(lines, block, out, callSlots, null);
                if (!out.equals(liveOut.get(i)) || !in.equals(liveIn.get(i))) {
                    changed = true;
                    liveOut.put(i, out);
                    liveIn.put(i, in);
                }
            }
        }

        Set<Integer> removed = new HashSet<>();
        for (int i = 0; i < blocks.size(); i++) {
            transfer(lines, blocks.get(i), liveOut.get(i), callSlots, removed);
        }
        return removed;
    }

    private Map<Integer, Set<String>> findCallSlots(List<String> lines, List<Block> blocks) {
        Map<Integer, Set<String>> result = new HashMap<>();
        for (Block block : blocks) {
            Set<String> recentStores = new HashSet<>();
            for (int i = block.start + 1; i < block.end; i++) {
                var parsed = MipsInstruction.parse(lines.get(i));
                if (parsed.isEmpty()) {
                    continue;
                }
                MipsInstruction instruction = parsed.get();
                if (instruction.opcode().equals("jal")) {
                    result.put(i, Set.copyOf(recentStores));
                    recentStores.clear();
                }
                String slot = instruction.directWordSlot();
                if (slot != null && instruction.opcode().equals("sw")) {
                    recentStores.add(slot);
                }
            }
        }
        return result;
    }

    private Set<String> transfer(List<String> lines, Block block, Set<String> out,
                                 Map<Integer, Set<String>> callSlots, Set<Integer> removed) {
        Set<String> live = new HashSet<>(out);
        for (int i = block.end - 1; i > block.start; i--) {
            var parsed = MipsInstruction.parse(lines.get(i));
            if (parsed.isEmpty()) {
                continue;
            }
            MipsInstruction instruction = parsed.get();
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

    private List<Block> findBlocks(List<String> lines) {
        int text = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).trim().equals(".text")) {
                text = i;
                break;
            }
        }
        if (text < 0) {
            return List.of();
        }
        List<Integer> labels = new ArrayList<>();
        for (int i = text + 1; i < lines.size(); i++) {
            if (MipsAssembly.isLabel(lines.get(i))) {
                labels.add(i);
            }
        }
        List<Block> blocks = new ArrayList<>();
        Map<String, Integer> indices = new HashMap<>();
        for (int i = 0; i < labels.size(); i++) {
            int start = labels.get(i);
            int end = i + 1 < labels.size() ? labels.get(i + 1) : lines.size();
            indices.put(MipsAssembly.labelName(lines.get(start)), i);
            blocks.add(new Block(start, end));
        }
        for (int i = 0; i < blocks.size(); i++) {
            Block block = blocks.get(i);
            for (int current = block.start + 1; current < block.end; current++) {
                var parsed = MipsInstruction.parse(lines.get(current));
                if (parsed.isEmpty()) {
                    continue;
                }
                MipsInstruction instruction = parsed.get();
                if (instruction.opcode().equals("bne") || instruction.opcode().equals("beq")) {
                    Integer successor = indices.get(instruction.operands().get(2));
                    if (successor != null && !block.successors.contains(successor)) {
                        block.successors.add(successor);
                    }
                }
            }
            int last = lastInstruction(lines, block);
            var parsed = last < 0 ? null : MipsInstruction.parse(lines.get(last));
            if (last < 0 || parsed.isEmpty()) {
                if (i + 1 < blocks.size()) {
                    block.successors.add(i + 1);
                }
                continue;
            }
            MipsInstruction instruction = parsed.get();
            if (instruction.opcode().equals("jr")) {
                continue;
            }
            if (instruction.opcode().equals("j")) {
                Integer successor = indices.get(instruction.operands().get(0));
                if (successor != null && !block.successors.contains(successor)) {
                    block.successors.add(successor);
                }
            } else if (i + 1 < blocks.size()) {
                block.successors.add(i + 1);
            }
        }
        return blocks;
    }

    private int lastInstruction(List<String> lines, Block block) {
        for (int i = block.end - 1; i > block.start; i--) {
            if (!lines.get(i).isBlank()) {
                return i;
            }
        }
        return -1;
    }
}
