package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsBasicBlock;
import opt.mips.model.MipsFunction;
import opt.mips.model.MipsInstruction;
import opt.mips.model.MipsModule;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 直线叶子函数使用活跃分析与冲突图着色；回边或调用函数回退到保守栈槽提升
public final class MipsGraphColoringPass implements OptPass<MipsModule> {
    private static final String[] SAVED = {"$s0", "$s1", "$s2", "$s3", "$s4", "$s5", "$s6", "$s7"};
    private static final String[] TEMPORARY = {"$t3", "$t4", "$t5", "$t6", "$t7", "$t8"};

    private static final class Analysis {
        private final Set<String> candidates = new HashSet<>();
        private final Map<String, Integer> scores = new HashMap<>();
        private final Map<String, Set<String>> interference = new HashMap<>();
        private final Set<String> crossesCall = new HashSet<>();
    }

    @Override
    public String name() {
        return "MIPS 活跃分析与图着色寄存器分配";
    }

    @Override
    public MipsModule run(MipsModule input, OptConfig config) {
        List<MipsFunction> functions = new ArrayList<>();
        for (MipsFunction function : input.functions()) {
            if (requiresFallback(function)) {
                MipsModule single = new MipsModule(List.of(), List.of(), List.of(function));
                functions.add(new MipsGlobalRegisterPass().run(single, config).functions().get(0));
            } else {
                functions.add(transformFunction(function));
            }
        }
        return input.withFunctions(functions);
    }

    private MipsFunction transformFunction(MipsFunction function) {
        Analysis analysis = analyze(function);
        Map<String, String> allocation = color(analysis, function.name().equals("main"));
        if (allocation.isEmpty()) {
            return function;
        }
        Map<String, String> saveSlots = new HashMap<>();
        for (Map.Entry<String, String> entry : allocation.entrySet()) {
            if (entry.getValue().startsWith("$s")) {
                saveSlots.putIfAbsent(entry.getValue(), entry.getKey());
            }
        }

        boolean main = function.name().equals("main");
        List<MipsBasicBlock> blocks = new ArrayList<>();
        for (MipsBasicBlock block : function.blocks()) {
            List<MipsInstruction> result = new ArrayList<>();
            for (MipsInstruction instruction : block.instructions()) {
                if (isMove(instruction, "$fp", "$sp")) {
                    result.add(instruction);
                    if (!main) {
                        appendSavedRegisters(result, saveSlots, false);
                    }
                    continue;
                }
                if (isMove(instruction, "$sp", "$fp") && !main) {
                    appendSavedRegisters(result, saveSlots, true);
                    result.add(instruction);
                    continue;
                }
                String slot = instruction.directWordSlot();
                String register = slot == null ? null : allocation.get(slot);
                if (register == null) {
                    result.add(instruction);
                    continue;
                }
                String operand = instruction.operands().get(0);
                if (!operand.equals(register)) {
                    result.add(new MipsInstruction("move", instruction.opcode().equals("lw")
                            ? List.of(operand, register) : List.of(register, operand)));
                }
            }
            blocks.add(block.withInstructions(result));
        }
        return function.withBlocks(blocks);
    }

    private boolean isMove(MipsInstruction instruction, String destination, String source) {
        return instruction.opcode().equals("move")
                && instruction.operands().equals(List.of(destination, source));
    }

    private boolean requiresFallback(MipsFunction function) {
        Map<String, Integer> labels = new HashMap<>();
        for (int i = 0; i < function.blocks().size(); i++) {
            labels.put(function.blocks().get(i).label(), i);
        }
        for (int block = 0; block < function.blocks().size(); block++) {
            for (MipsInstruction instruction : function.blocks().get(block).instructions()) {
                if (instruction.opcode().equals("jal")) {
                    return true;
                }
                if (instruction.opcode().equals("j") || instruction.opcode().equals("bne")
                        || instruction.opcode().equals("beq")) {
                    int operand = instruction.opcode().equals("j") ? 0 : 2;
                    Integer target = labels.get(instruction.operands().get(operand));
                    if (target != null && target <= block) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private Analysis analyze(MipsFunction function) {
        Analysis result = new Analysis();
        Set<String> excluded = callArgumentSlots(function);
        int frameSize = frameSize(function);
        Map<MipsInstruction, Integer> loopDepths = loopDepths(function);
        for (MipsBasicBlock block : function.blocks()) {
            for (MipsInstruction instruction : block.instructions()) {
                String slot = instruction.directWordSlot();
                if (slot == null || excluded.contains(slot) || slotOffset(slot) >= frameSize
                        || instruction.operands().get(0).equals("$fp")
                        || instruction.operands().get(0).equals("$ra")) {
                    continue;
                }
                result.candidates.add(slot);
                int depth = loopDepths.getOrDefault(instruction, 0);
                int weight = depth == 0 ? 1 : depth == 1 ? 10 : 100;
                result.scores.merge(slot, weight, Integer::sum);
            }
        }
        for (String candidate : result.candidates) {
            result.interference.put(candidate, new HashSet<>());
        }

        List<MipsBasicBlock> blocks = function.blocks();
        Map<String, Integer> slotBlocks = new HashMap<>();
        Set<String> multipleBlocks = new HashSet<>();
        for (int block = 0; block < blocks.size(); block++) {
            for (MipsInstruction instruction : blocks.get(block).instructions()) {
                String slot = instruction.directWordSlot();
                if (slot == null || !result.candidates.contains(slot)) {
                    continue;
                }
                Integer previous = slotBlocks.putIfAbsent(slot, block);
                if (previous != null && previous != block) {
                    multipleBlocks.add(slot);
                }
            }
        }
        result.crossesCall.addAll(multipleBlocks);
        List<List<Integer>> successors = findSuccessors(blocks);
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
                Set<String> in = transfer(blocks.get(i), out, result, null);
                if (!out.equals(liveOut.get(i)) || !in.equals(liveIn.get(i))) {
                    liveOut.put(i, out);
                    liveIn.put(i, in);
                    changed = true;
                }
            }
        }
        for (int i = 0; i < blocks.size(); i++) {
            transfer(blocks.get(i), liveOut.get(i), result, result.interference);
        }
        return result;
    }

    private Set<String> transfer(MipsBasicBlock block, Set<String> out,
                                 Analysis analysis, Map<String, Set<String>> interference) {
        Set<String> live = new HashSet<>(out);
        live.retainAll(analysis.candidates);
        List<MipsInstruction> instructions = block.instructions();
        for (int i = instructions.size() - 1; i >= 0; i--) {
            MipsInstruction instruction = instructions.get(i);
            if (instruction.opcode().equals("jal")) {
                analysis.crossesCall.addAll(live);
                continue;
            }
            String slot = instruction.directWordSlot();
            if (slot == null || !analysis.candidates.contains(slot)) {
                continue;
            }
            if (instruction.opcode().equals("sw")) {
                if (interference != null) {
                    for (String other : live) {
                        if (!other.equals(slot)) {
                            interference.get(slot).add(other);
                            interference.get(other).add(slot);
                        }
                    }
                }
                live.remove(slot);
            } else {
                live.add(slot);
            }
        }
        return live;
    }

    private Map<String, String> color(Analysis analysis, boolean main) {
        Map<String, String> allocation = new LinkedHashMap<>();
        List<String> ordered = new ArrayList<>(analysis.candidates);
        ordered.sort(Comparator.<String>comparingInt(slot -> analysis.scores.getOrDefault(slot, 0))
                .reversed().thenComparing(Comparator.naturalOrder()));
        for (int pass = 0; pass < 2; pass++) {
            for (String slot : ordered) {
                boolean crossesCall = analysis.crossesCall.contains(slot);
                if ((pass == 0) != crossesCall || allocation.containsKey(slot)) {
                    continue;
                }
                Set<String> used = new HashSet<>();
                for (String neighbor : analysis.interference.get(slot)) {
                    String register = allocation.get(neighbor);
                    if (register != null) {
                        used.add(register);
                    }
                }
                String selected = selectRegister(used, crossesCall ? SAVED : TEMPORARY);
                if (selected == null && !crossesCall) {
                    selected = selectRegister(used, SAVED);
                }
                if (selected != null && selected.startsWith("$s") && !main
                        && analysis.scores.getOrDefault(slot, 0) <= 4) {
                    selected = null;
                }
                if (selected != null) {
                    allocation.put(slot, selected);
                }
            }
        }
        return allocation;
    }

    private String selectRegister(Set<String> used, String[] registers) {
        for (String register : registers) {
            if (!used.contains(register)) {
                return register;
            }
        }
        return null;
    }

    private void appendSavedRegisters(List<MipsInstruction> output,
                                      Map<String, String> saveSlots, boolean load) {
        for (String register : SAVED) {
            String slot = saveSlots.get(register);
            if (slot != null) {
                output.add(new MipsInstruction(load ? "lw" : "sw", List.of(register, slot)));
            }
        }
    }

    private Set<String> callArgumentSlots(MipsFunction function) {
        Set<String> result = new HashSet<>();
        for (MipsBasicBlock block : function.blocks()) {
            Set<String> recent = new HashSet<>();
            for (MipsInstruction instruction : block.instructions()) {
                if (instruction.opcode().equals("jal")) {
                    result.addAll(recent);
                    recent.clear();
                    continue;
                }
                String slot = instruction.directWordSlot();
                if (slot != null && instruction.opcode().equals("sw")) {
                    recent.add(slot);
                }
            }
        }
        return result;
    }

    private Map<MipsInstruction, Integer> loopDepths(MipsFunction function) {
        List<MipsInstruction> flat = new ArrayList<>();
        Map<String, Integer> labels = new HashMap<>();
        for (MipsBasicBlock block : function.blocks()) {
            labels.put(block.label(), flat.size());
            flat.addAll(block.instructions());
        }
        Map<MipsInstruction, Integer> depths = new IdentityHashMap<>();
        for (int i = 0; i < flat.size(); i++) {
            MipsInstruction instruction = flat.get(i);
            boolean branch = instruction.opcode().equals("bne") || instruction.opcode().equals("beq");
            if (!instruction.opcode().equals("j") && !branch) {
                continue;
            }
            Integer target = labels.get(instruction.operands().get(branch ? 2 : 0));
            if (target == null || target >= i) {
                continue;
            }
            for (int current = target; current <= i; current++) {
                depths.merge(flat.get(current), 1, Integer::sum);
            }
        }
        return depths;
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
            if (instructions.isEmpty()) {
                if (i + 1 < blocks.size()) {
                    result.get(i).add(i + 1);
                }
                continue;
            }
            int lastIndex = instructions.size() - 1;
            MipsInstruction last = instructions.get(lastIndex);
            if (last.opcode().equals("jr")) {
                continue;
            }
            if (last.opcode().equals("j")) {
                addSuccessor(result.get(i), indices, last.operands().get(0));
                if (lastIndex > 0) {
                    MipsInstruction previous = instructions.get(lastIndex - 1);
                    if (isBranch(previous)) {
                        addSuccessor(result.get(i), indices, previous.operands().get(2));
                    }
                }
                continue;
            }
            if (isBranch(last)) {
                addSuccessor(result.get(i), indices, last.operands().get(2));
            }
            if (i + 1 < blocks.size()) {
                result.get(i).add(i + 1);
            }
        }
        return result;
    }

    private boolean isBranch(MipsInstruction instruction) {
        return instruction.opcode().equals("bne") || instruction.opcode().equals("beq");
    }

    private void addSuccessor(List<Integer> successors, Map<String, Integer> indices, String target) {
        Integer successor = indices.get(target);
        if (successor != null && !successors.contains(successor)) {
            successors.add(successor);
        }
    }

    private int frameSize(MipsFunction function) {
        if (!function.blocks().isEmpty() && !function.blocks().get(0).instructions().isEmpty()) {
            MipsInstruction instruction = function.blocks().get(0).instructions().get(0);
            if (instruction.opcode().equals("addiu")) {
                return -Integer.parseInt(instruction.operands().get(2));
            }
        }
        return Integer.MAX_VALUE;
    }

    private int slotOffset(String slot) {
        int left = slot.indexOf('(');
        return left < 0 ? Integer.MAX_VALUE : Integer.parseInt(slot.substring(0, left));
    }
}
