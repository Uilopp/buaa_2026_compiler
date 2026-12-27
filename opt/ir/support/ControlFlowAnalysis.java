package opt.ir.support;

import ir.model.IrBasicBlock;
import ir.model.IrBranch;
import ir.model.IrFunction;
import ir.model.IrInstruction;
import ir.model.IrJump;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// CFG 可达性 支配关系和自然循环分析
public final class ControlFlowAnalysis {
    public record Loop(int header, Set<Integer> blocks) {
    }

    private final int blockCount;
    private final List<List<Integer>> successors = new ArrayList<>();
    private final List<List<Integer>> predecessors = new ArrayList<>();
    private final Set<Integer> reachable = new LinkedHashSet<>();
    private final List<Set<Integer>> dominators = new ArrayList<>();
    private final List<Integer> immediateDominators = new ArrayList<>();

    public ControlFlowAnalysis(IrFunction function) {
        List<IrBasicBlock> blocks = function.basicBlocks();
        blockCount = blocks.size();
        Map<String, Integer> indices = new HashMap<>();
        for (int i = 0; i < blocks.size(); i++) {
            indices.put(blocks.get(i).label(), i);
            successors.add(new ArrayList<>());
            predecessors.add(new ArrayList<>());
        }
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i).instructions().isEmpty()) {
                continue;
            }
            IrInstruction last = blocks.get(i).instructions().get(blocks.get(i).instructions().size() - 1);
            if (last instanceof IrBranch branch) {
                addSuccessor(i, indices.get(branch.trueLabel()));
                addSuccessor(i, indices.get(branch.falseLabel()));
            } else if (last instanceof IrJump jump) {
                addSuccessor(i, indices.get(jump.targetLabel()));
            }
        }
        computeReachability();
        computeDominators();
        computeImmediateDominators();
    }

    public List<List<Integer>> successors() {
        return successors;
    }

    public List<List<Integer>> predecessors() {
        return predecessors;
    }

    public Set<Integer> reachable() {
        return reachable;
    }

    public List<Integer> immediateDominators() {
        return immediateDominators;
    }

    public List<Set<Integer>> dominators() {
        return dominators;
    }

    public List<Loop> naturalLoops() {
        List<Loop> result = new ArrayList<>();
        for (int block = 0; block < blockCount; block++) {
            if (!reachable.contains(block)) {
                continue;
            }
            for (int header : successors.get(block)) {
                if (!dominators.get(block).contains(header)) {
                    continue;
                }
                Set<Integer> loop = new LinkedHashSet<>();
                loop.add(header);
                Deque<Integer> work = new ArrayDeque<>();
                work.add(block);
                while (!work.isEmpty()) {
                    int current = work.remove();
                    if (!loop.add(current)) {
                        continue;
                    }
                    for (int predecessor : predecessors.get(current)) {
                        work.add(predecessor);
                    }
                }
                result.add(new Loop(header, loop));
            }
        }
        result.sort((left, right) -> Integer.compare(left.blocks().size(), right.blocks().size()));
        return result;
    }

    private void addSuccessor(int from, Integer to) {
        if (to == null) {
            return;
        }
        successors.get(from).add(to);
        predecessors.get(to).add(from);
    }

    private void computeReachability() {
        if (blockCount == 0) {
            return;
        }
        Deque<Integer> work = new ArrayDeque<>();
        work.add(0);
        while (!work.isEmpty()) {
            int current = work.remove();
            if (!reachable.add(current)) {
                continue;
            }
            for (int next : successors.get(current)) {
                work.add(next);
            }
        }
    }

    private void computeDominators() {
        Set<Integer> all = Set.copyOf(reachable);
        for (int i = 0; i < blockCount; i++) {
            dominators.add(new LinkedHashSet<>());
            immediateDominators.add(-1);
        }
        if (blockCount == 0) {
            return;
        }
        for (int block : reachable) {
            dominators.get(block).addAll(block == 0 ? Set.of(0) : all);
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int block : reachable) {
                if (block == 0) {
                    continue;
                }
                Set<Integer> next = null;
                for (int predecessor : predecessors.get(block)) {
                    if (!reachable.contains(predecessor)) {
                        continue;
                    }
                    if (next == null) {
                        next = new LinkedHashSet<>(dominators.get(predecessor));
                    } else {
                        next.retainAll(dominators.get(predecessor));
                    }
                }
                if (next == null) {
                    next = new LinkedHashSet<>();
                }
                next.add(block);
                if (!next.equals(dominators.get(block))) {
                    dominators.get(block).clear();
                    dominators.get(block).addAll(next);
                    changed = true;
                }
            }
        }
    }

    private void computeImmediateDominators() {
        for (int block : reachable) {
            if (block == 0) {
                continue;
            }
            int best = -1;
            int bestSize = -1;
            for (int candidate : dominators.get(block)) {
                if (candidate != block && dominators.get(candidate).size() > bestSize) {
                    best = candidate;
                    bestSize = dominators.get(candidate).size();
                }
            }
            immediateDominators.set(block, best);
        }
    }
}
