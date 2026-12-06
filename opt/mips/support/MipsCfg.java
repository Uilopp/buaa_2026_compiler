package opt.mips.support;

import backend.mips.model.LabelRef;
import backend.mips.model.MipsBasicBlock;
import backend.mips.model.MipsFunction;
import backend.mips.model.MipsInstruction;
import backend.mips.model.MipsOpcode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 所有机器级 Pass 共享的 CFG、标签和控制流解释。
public final class MipsCfg {
    private final List<MipsBasicBlock> blocks;
    private final Map<String, Integer> indices = new HashMap<>();
    private final List<List<Integer>> successors;
    private final List<Set<Integer>> predecessors;
    private Map<String, Set<String>> explicitPredecessors;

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
            if (instructions.isEmpty() || fallsThrough(instructions.get(instructions.size() - 1))) {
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

    private boolean fallsThrough(MipsInstruction last) {
        return last.opcode() != MipsOpcode.J && last.opcode() != MipsOpcode.JR;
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

    // 循环旋转只接受显式跳转到 header 的前驱；索引按需构建，避免影响其他 Pass。
    public Set<String> explicitPredecessorLabels(String target) {
        if (explicitPredecessors == null) {
            explicitPredecessors = new HashMap<>();
            for (MipsBasicBlock block : blocks) {
                for (MipsInstruction instruction : block.instructions()) {
                    if (instruction.isBranch() || instruction.isJump()) {
                        explicitPredecessors.computeIfAbsent(instruction.branchTarget().name(),
                                key -> new LinkedHashSet<>()).add(block.label());
                    }
                }
            }
        }
        return explicitPredecessors.getOrDefault(target, Set.of());
    }

    public Integer blockIndex(String label) {
        return indices.get(label);
    }

    public Map<MipsInstruction, Integer> loopDepths() {
        List<MipsInstruction> flat = new ArrayList<>();
        Map<String, Integer> labels = new HashMap<>();
        for (MipsBasicBlock block : blocks) {
            labels.put(block.label(), flat.size());
            flat.addAll(block.instructions());
        }
        Map<MipsInstruction, Integer> depths = new IdentityHashMap<>();
        for (int i = 0; i < flat.size(); i++) {
            MipsInstruction instruction = flat.get(i);
            if (!instruction.isBranch() && !instruction.isJump()) {
                continue;
            }
            Integer target = labels.get(instruction.branchTarget().name());
            if (target == null || target >= i) {
                continue;
            }
            for (int current = target; current <= i; current++) {
                depths.merge(flat.get(current), 1, Integer::sum);
            }
        }
        return depths;
    }
}
