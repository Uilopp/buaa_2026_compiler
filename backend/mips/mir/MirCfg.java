package backend.mips.mir;

import backend.mips.model.MipsOpcode;
import backend.mips.model.Reg;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 分配前的控制流。退出系统调用不属于普通返回型系统调用，不能产生顺序后继。
public final class MirCfg {
    private final List<MirBasicBlock> blocks;
    private final Map<String, Integer> labels = new HashMap<>();
    private final List<List<Integer>> successors = new ArrayList<>();
    private final List<Set<Integer>> predecessors = new ArrayList<>();
    private final List<BitSet> loops = new ArrayList<>();

    public MirCfg(MirFunction function) {
        blocks = function.blocks();
        for (int i = 0; i < blocks.size(); i++) {
            labels.put(blocks.get(i).label(), i);
            successors.add(new ArrayList<>());
            predecessors.add(new LinkedHashSet<>());
        }
        for (int i = 0; i < blocks.size(); i++) {
            List<MirInstruction> instructions = blocks.get(i).instructions();
            for (MirInstruction instruction : instructions) {
                if (instruction.isBranch() || instruction.isJump()) {
                    addEdge(i, labels.get(instruction.label(instruction.isBranch() ? 2 : 0).name()));
                }
            }
            if (instructions.isEmpty() || fallsThrough(instructions)) {
                addEdge(i, i + 1 < blocks.size() ? i + 1 : null);
            }
        }
        findNaturalLoops();
    }

    public List<List<Integer>> successors() {
        return successors;
    }

    public List<Set<Integer>> predecessors() {
        return predecessors;
    }

    public Map<MirInstruction, Integer> loopDepths() {
        int[] depths = new int[blocks.size()];
        for (BitSet loop : loops) {
            for (int block = loop.nextSetBit(0); block >= 0; block = loop.nextSetBit(block + 1)) {
                depths[block]++;
            }
        }
        Map<MirInstruction, Integer> result = new IdentityHashMap<>();
        for (int block = 0; block < blocks.size(); block++) {
            for (MirInstruction instruction : blocks.get(block).instructions()) {
                result.put(instruction, depths[block]);
            }
        }
        return result;
    }

    private boolean fallsThrough(List<MirInstruction> instructions) {
        MirInstruction last = instructions.get(instructions.size() - 1);
        if (last.isJump() || last.isReturn()) {
            return false;
        }
        if (last.opcode() == MipsOpcode.SYSCALL && instructions.size() >= 2) {
            MirInstruction setup = instructions.get(instructions.size() - 2);
            return setup.opcode() != MipsOpcode.LI
                    || !(setup.register(0).equals(Reg.V0) && setup.immediate(1).value() == 10);
        }
        return true;
    }

    private void addEdge(int source, Integer target) {
        if (target == null || successors.get(source).contains(target)) {
            return;
        }
        successors.get(source).add(target);
        predecessors.get(target).add(source);
    }

    private void findNaturalLoops() {
        int count = blocks.size();
        BitSet reachable = new BitSet(count);
        if (count > 0) {
            ArrayDeque<Integer> work = new ArrayDeque<>();
            work.add(0);
            while (!work.isEmpty()) {
                int block = work.remove();
                if (reachable.get(block)) {
                    continue;
                }
                reachable.set(block);
                work.addAll(successors.get(block));
            }
        }
        List<BitSet> dominators = new ArrayList<>();
        for (int block = 0; block < count; block++) {
            BitSet initial = new BitSet(count);
            if (reachable.get(block)) {
                initial.or(reachable);
            }
            dominators.add(initial);
        }
        if (count > 0) {
            dominators.get(0).clear();
            dominators.get(0).set(0);
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int block = 1; block < count; block++) {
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
                    next = new BitSet(count);
                }
                next.set(block);
                if (!next.equals(dominators.get(block))) {
                    dominators.set(block, next);
                    changed = true;
                }
            }
        }
        Map<Integer, BitSet> byHeader = new HashMap<>();
        for (int latch = 0; latch < count; latch++) {
            if (!reachable.get(latch)) {
                continue;
            }
            for (int header : successors.get(latch)) {
                if (!dominators.get(latch).get(header)) {
                    continue;
                }
                BitSet members = byHeader.computeIfAbsent(header, ignored -> {
                    BitSet created = new BitSet(count);
                    created.set(header);
                    return created;
                });
                ArrayDeque<Integer> work = new ArrayDeque<>();
                work.add(latch);
                while (!work.isEmpty()) {
                    int block = work.remove();
                    if (members.get(block)) {
                        continue;
                    }
                    members.set(block);
                    work.addAll(predecessors.get(block));
                }
            }
        }
        loops.addAll(byHeader.values());
    }
}
