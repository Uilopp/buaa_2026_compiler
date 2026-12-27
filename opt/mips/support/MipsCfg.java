package opt.mips.support;

import backend.mips.model.LabelRef;
import backend.mips.model.MipsBasicBlock;
import backend.mips.model.MipsFunction;
import backend.mips.model.MipsInstruction;
import backend.mips.model.MipsOpcode;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 所有机器级 Pass 共享的 CFG、标签和控制流解释。
public final class MipsCfg {
    public record Loop(int header, Set<Integer> blocks, Set<Integer> latches) {
    }

    private final List<MipsBasicBlock> blocks;
    private final Map<String, Integer> indices = new HashMap<>();
    private final List<List<Integer>> successors;
    private final List<Set<Integer>> predecessors;
    private List<Loop> naturalLoops;

    public MipsCfg(MipsFunction function) {
        blocks = function.blocks();
        successors = new ArrayList<>();
        predecessors = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            indices.put(blocks.get(i).label(), i);
            successors.add(new ArrayList<>());
            predecessors.add(new LinkedHashSet<>());
        }
        for (int i = 0; i < blocks.size(); i++) {
            List<MipsInstruction> instructions = blocks.get(i).instructions();
            for (MipsInstruction instruction : instructions) {
                if (instruction.isBranch() || instruction.isJump()) {
                    addSuccessor(i, instruction.branchTarget());
                }
            }
            if (instructions.isEmpty() || fallsThrough(instructions)) {
                if (i + 1 < blocks.size()) {
                    addSuccessor(i, i + 1);
                }
            }
        }
        for (int i = 0; i < successors.size(); i++) {
            for (int successor : successors.get(i)) {
                predecessors.get(successor).add(i);
            }
        }
    }

    private boolean fallsThrough(List<MipsInstruction> instructions) {
        MipsInstruction last = instructions.get(instructions.size() - 1);
        if (last.opcode() == MipsOpcode.J || last.opcode() == MipsOpcode.JR) {
            return false;
        }
        if (last.opcode() == MipsOpcode.SYSCALL && instructions.size() >= 2) {
            MipsInstruction setup = instructions.get(instructions.size() - 2);
            return setup.opcode() != MipsOpcode.LI || setup.imm(1).value() != 10;
        }
        return true;
    }

    private void addSuccessor(int source, LabelRef target) {
        Integer index = indices.get(target.name());
        if (index != null) {
            addSuccessor(source, index);
        }
    }

    private void addSuccessor(int source, int target) {
        if (!successors.get(source).contains(target)) {
            successors.get(source).add(target);
        }
    }

    public List<Integer> successors(int block) {
        return successors.get(block);
    }

    public Set<Integer> predecessors(int block) {
        return predecessors.get(block);
    }

    public Set<String> predecessorLabels(String target) {
        Integer targetIndex = indices.get(target);
        if (targetIndex == null) {
            return Set.of();
        }
        Set<String> result = new LinkedHashSet<>();
        for (int predecessor : predecessors(targetIndex)) {
            result.add(blocks.get(predecessor).label());
        }
        return result;
    }

    public Map<MipsInstruction, Integer> loopDepths() {
        int[] blockDepths = new int[blocks.size()];
        for (Loop loop : naturalLoops()) {
            for (int block : loop.blocks()) {
                blockDepths[block]++;
            }
        }
        Map<MipsInstruction, Integer> depths = new IdentityHashMap<>();
        for (int block = 0; block < blocks.size(); block++) {
            for (MipsInstruction instruction : blocks.get(block).instructions()) {
                depths.put(instruction, blockDepths[block]);
            }
        }
        return depths;
    }

    public List<Loop> naturalLoops() {
        if (naturalLoops != null) {
            return naturalLoops;
        }
        int blockCount = blocks.size();
        BitSet reachable = new BitSet(blockCount);
        if (!blocks.isEmpty()) {
            java.util.ArrayDeque<Integer> work = new java.util.ArrayDeque<>();
            work.add(0);
            while (!work.isEmpty()) {
                int current = work.remove();
                if (reachable.get(current)) {
                    continue;
                }
                reachable.set(current);
                work.addAll(successors.get(current));
            }
        }

        List<BitSet> dominators = new ArrayList<>();
        for (int i = 0; i < blockCount; i++) {
            BitSet initial = new BitSet(blockCount);
            if (reachable.get(i)) {
                initial.or(reachable);
            }
            dominators.add(initial);
        }
        if (!blocks.isEmpty()) {
            dominators.get(0).clear();
            dominators.get(0).set(0);
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int block = 1; block < blockCount; block++) {
                if (!reachable.get(block)) {
                    continue;
                }
                BitSet next = null;
                for (int predecessor : predecessors.get(block)) {
                    if (!reachable.get(predecessor)) {
                        continue;
                    }
                    if (next == null) {
                        next = (BitSet) dominators.get(predecessor).clone();
                    } else {
                        next.and(dominators.get(predecessor));
                    }
                }
                if (next == null) {
                    next = new BitSet(blockCount);
                }
                next.set(block);
                if (!next.equals(dominators.get(block))) {
                    dominators.set(block, next);
                    changed = true;
                }
            }
        }

        Map<Integer, BitSet> membersByHeader = new HashMap<>();
        Map<Integer, Set<Integer>> latchesByHeader = new HashMap<>();
        for (int latch = 0; latch < blockCount; latch++) {
            if (!reachable.get(latch)) {
                continue;
            }
            for (int header : successors.get(latch)) {
                if (!dominators.get(latch).get(header)) {
                    continue;
                }
                // 同一头结点的多个回边属于同一个自然循环，合并后再计算嵌套深度。
                BitSet members = membersByHeader.computeIfAbsent(header, ignored -> {
                    BitSet created = new BitSet(blockCount);
                    created.set(header);
                    return created;
                });
                latchesByHeader.computeIfAbsent(header, ignored -> new LinkedHashSet<>()).add(latch);
                java.util.ArrayDeque<Integer> work = new java.util.ArrayDeque<>();
                work.add(latch);
                while (!work.isEmpty()) {
                    int current = work.remove();
                    if (members.get(current)) {
                        continue;
                    }
                    members.set(current);
                    for (int predecessor : predecessors.get(current)) {
                        if (reachable.get(predecessor)) {
                            work.add(predecessor);
                        }
                    }
                }
            }
        }
        List<Loop> result = new ArrayList<>();
        for (Map.Entry<Integer, BitSet> entry : membersByHeader.entrySet()) {
            Set<Integer> members = new LinkedHashSet<>();
            for (int block = entry.getValue().nextSetBit(0); block >= 0;
                 block = entry.getValue().nextSetBit(block + 1)) {
                members.add(block);
            }
            result.add(new Loop(entry.getKey(), Set.copyOf(members),
                    Set.copyOf(latchesByHeader.getOrDefault(entry.getKey(), Set.of()))));
        }
        result.sort((left, right) -> Integer.compare(left.blocks().size(), right.blocks().size()));
        naturalLoops = List.copyOf(result);
        return naturalLoops;
    }
}
