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

// 将高频虚拟栈槽提升到被调用者保存寄存器，入口保存并在返回点恢复
public final class MipsGlobalRegisterPass implements OptPass<MipsModule> {
    private static final String[] REGISTERS = {"$s0", "$s1", "$s2", "$s3", "$s4", "$s5", "$s6", "$s7"};

    @Override
    public String name() {
        return "MIPS 函数级全局寄存器提升";
    }

    @Override
    public MipsModule run(MipsModule input, OptConfig config) {
        List<MipsFunction> functions = new ArrayList<>();
        for (MipsFunction function : input.functions()) {
            functions.add(transformFunction(function));
        }
        return input.withFunctions(functions);
    }

    private MipsFunction transformFunction(MipsFunction function) {
        Set<String> excluded = callArgumentSlots(function);
        Map<String, Integer> scores = scoreSlots(function, excluded);
        List<Map.Entry<String, Integer>> candidates = new ArrayList<>(scores.entrySet());
        candidates.sort(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                .thenComparing(Map.Entry.comparingByKey()));
        Map<String, String> allocation = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> candidate : candidates) {
            if (allocation.size() >= REGISTERS.length || candidate.getValue() < 5) {
                break;
            }
            allocation.put(candidate.getKey(), REGISTERS[allocation.size()]);
        }
        extendCallFreeAllocation(function, scores, excluded, allocation);

        List<MipsBasicBlock> blocks = new ArrayList<>();
        boolean main = function.name().equals("main");
        for (MipsBasicBlock block : function.blocks()) {
            List<MipsInstruction> result = new ArrayList<>();
            for (MipsInstruction instruction : block.instructions()) {
                if (isMove(instruction, "$fp", "$sp")) {
                    result.add(instruction);
                    if (!main) {
                        appendSavedRegisters(result, allocation, false);
                    }
                    continue;
                }
                if (isMove(instruction, "$sp", "$fp") && !main) {
                    appendSavedRegisters(result, allocation, true);
                    result.add(instruction);
                    continue;
                }
                String register = allocation.get(instruction.directWordSlot());
                if (register == null) {
                    result.add(instruction);
                    continue;
                }
                if (instruction.opcode().equals("lw")) {
                    if (!instruction.operands().get(0).equals(register)) {
                        result.add(new MipsInstruction("move",
                                List.of(instruction.operands().get(0), register)));
                    }
                } else if (!instruction.operands().get(0).equals(register)) {
                    result.add(new MipsInstruction("move",
                            List.of(register, instruction.operands().get(0))));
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

    private void appendSavedRegisters(List<MipsInstruction> output,
                                      Map<String, String> allocation, boolean load) {
        for (Map.Entry<String, String> entry : allocation.entrySet()) {
            if (!entry.getValue().startsWith("$t")) {
                output.add(new MipsInstruction(load ? "lw" : "sw",
                        List.of(entry.getValue(), entry.getKey())));
            }
        }
    }

    private void extendCallFreeAllocation(MipsFunction function, Map<String, Integer> scores,
                                          Set<String> excluded, Map<String, String> allocation) {
        String[] available = {"$t3", "$t4", "$t5", "$t6", "$t7", "$t8"};
        Map<String, Integer> slotBlocks = new HashMap<>();
        Set<String> multipleBlocks = new HashSet<>();
        Set<Integer> callBlocks = new HashSet<>();
        for (int block = 0; block < function.blocks().size(); block++) {
            for (MipsInstruction instruction : function.blocks().get(block).instructions()) {
                if (instruction.opcode().equals("jal")) {
                    callBlocks.add(block);
                }
                String slot = instruction.directWordSlot();
                if (slot == null || excluded.contains(slot)) {
                    continue;
                }
                Integer previous = slotBlocks.putIfAbsent(slot, block);
                if (previous != null && previous != block) {
                    multipleBlocks.add(slot);
                }
            }
        }
        for (int currentBlock = 0; currentBlock < function.blocks().size(); currentBlock++) {
            if (callBlocks.contains(currentBlock)) {
                continue;
            }
            List<Map.Entry<String, Integer>> candidates = new ArrayList<>();
            for (Map.Entry<String, Integer> entry : slotBlocks.entrySet()) {
                String slot = entry.getKey();
                if (entry.getValue() == currentBlock && !multipleBlocks.contains(slot)
                        && !allocation.containsKey(slot) && scores.getOrDefault(slot, 0) >= 5) {
                    candidates.add(Map.entry(slot, scores.get(slot)));
                }
            }
            candidates.sort(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                    .thenComparing(Map.Entry.comparingByKey()));
            int assigned = 0;
            for (Map.Entry<String, Integer> candidate : candidates) {
                if (assigned >= available.length) {
                    break;
                }
                allocation.put(candidate.getKey(), available[assigned++]);
            }
        }
    }

    private Map<String, Integer> scoreSlots(MipsFunction function, Set<String> excluded) {
        Map<MipsInstruction, Integer> loopDepths = loopDepths(function);
        Map<String, Integer> scores = new HashMap<>();
        for (MipsBasicBlock block : function.blocks()) {
            for (MipsInstruction instruction : block.instructions()) {
                String slot = instruction.directWordSlot();
                if (slot == null || excluded.contains(slot)) {
                    continue;
                }
                int depth = loopDepths.getOrDefault(instruction, 0);
                int weight = depth == 0 ? 1 : depth == 1 ? 10 : 100;
                scores.merge(slot, weight, Integer::sum);
            }
        }
        return scores;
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
}
