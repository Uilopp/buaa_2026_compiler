package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsAssembly;
import opt.mips.model.MipsInstruction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 将高频虚拟栈槽提升到被调用者保存寄存器 入口保存 返回点恢复
public final class MipsGlobalRegisterPass implements OptPass<String> {
    private static final String[] REGISTERS = {"$s0", "$s1", "$s2", "$s3", "$s4", "$s5", "$s6", "$s7"};

    private record Region(int start, int end, int prologue) {
    }

    @Override
    public String name() {
        return "MIPS 函数级全局寄存器提升";
    }

    @Override
    public String run(String input, OptConfig config) {
        List<String> lines = MipsAssembly.lines(input);
        List<String> result = new ArrayList<>();
        int cursor = 0;
        for (Region region : findRegions(lines)) {
            result.addAll(lines.subList(cursor, region.start()));
            result.addAll(transformRegion(lines, region));
            cursor = region.end();
        }
        result.addAll(lines.subList(cursor, lines.size()));
        return MipsAssembly.text(result);
    }

    private List<String> transformRegion(List<String> lines, Region region) {
        Set<String> excluded = callArgumentSlots(lines, region);
        Map<String, Integer> scores = scoreSlots(lines, region, excluded);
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
        extendCallFreeAllocation(lines, region, scores, excluded, allocation);
        List<String> result = new ArrayList<>();
        boolean main = lines.get(region.start()).trim().equals("main:");
        for (int i = region.start(); i < region.end(); i++) {
            if (i == region.prologue()) {
                result.add(lines.get(i));
                if (!main) {
                    appendSavedRegisters(result, allocation, false);
                }
                continue;
            }
            String line = lines.get(i).trim();
            if (line.equals("move $sp, $fp") && !main) {
                appendSavedRegisters(result, allocation, true);
                result.add(lines.get(i));
                continue;
            }
            var parsed = MipsInstruction.parse(line);
            if (parsed.isEmpty()) {
                result.add(lines.get(i));
                continue;
            }
            MipsInstruction instruction = parsed.get();
            String register = allocation.get(instruction.directWordSlot());
            if (register == null) {
                result.add(lines.get(i));
                continue;
            }
            if (instruction.opcode().equals("lw")) {
                if (!instruction.operands().get(0).equals(register)) {
                    result.add(new MipsInstruction("move",
                            List.of(instruction.operands().get(0), register)).format());
                }
            } else if (!instruction.operands().get(0).equals(register)) {
                result.add(new MipsInstruction("move",
                        List.of(register, instruction.operands().get(0))).format());
            }
        }
        return result;
    }

    private void appendSavedRegisters(List<String> output, Map<String, String> allocation, boolean load) {
        for (Map.Entry<String, String> entry : allocation.entrySet()) {
            if (!entry.getValue().startsWith("$t")) {
                output.add(new MipsInstruction(load ? "lw" : "sw",
                        List.of(entry.getValue(), entry.getKey())).format());
            }
        }
    }

    private void extendCallFreeAllocation(List<String> lines, Region region,
                                          Map<String, Integer> scores, Set<String> excluded,
                                          Map<String, String> allocation) {
        // $t9 由大偏移地址计算保留，不能参与栈槽提升
        String[] available = {"$t3", "$t4", "$t5", "$t6", "$t7", "$t8"};
        Map<String, Integer> slotBlocks = new HashMap<>();
        Set<String> multipleBlocks = new HashSet<>();
        Set<Integer> callBlocks = new HashSet<>();
        int block = 0;
        for (int i = region.start(); i < region.end(); i++) {
            if (MipsAssembly.isLabel(lines.get(i))) {
                block++;
                continue;
            }
            var parsed = MipsInstruction.parse(lines.get(i));
            if (parsed.isEmpty()) {
                continue;
            }
            MipsInstruction instruction = parsed.get();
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
        for (int currentBlock = 0; currentBlock <= block; currentBlock++) {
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

    private Map<String, Integer> scoreSlots(List<String> lines, Region region, Set<String> excluded) {
        Map<Integer, Integer> loopDepths = loopDepths(lines, region);
        Map<String, Integer> scores = new HashMap<>();
        for (int i = region.start(); i < region.end(); i++) {
            var parsed = MipsInstruction.parse(lines.get(i));
            if (parsed.isEmpty()) {
                continue;
            }
            MipsInstruction instruction = parsed.get();
            String slot = instruction.directWordSlot();
            if (slot == null || excluded.contains(slot)) {
                continue;
            }
            int depth = loopDepths.getOrDefault(i, 0);
            int weight = depth == 0 ? 1 : depth == 1 ? 10 : 100;
            scores.merge(slot, weight, Integer::sum);
        }
        return scores;
    }

    private Map<Integer, Integer> loopDepths(List<String> lines, Region region) {
        Map<String, Integer> labels = new HashMap<>();
        for (int i = region.start(); i < region.end(); i++) {
            if (MipsAssembly.isLabel(lines.get(i))) {
                labels.put(MipsAssembly.labelName(lines.get(i)), i);
            }
        }
        Map<Integer, Integer> depths = new HashMap<>();
        for (int i = region.start(); i < region.end(); i++) {
            var parsed = MipsInstruction.parse(lines.get(i));
            if (parsed.isEmpty()) {
                continue;
            }
            MipsInstruction instruction = parsed.get();
            boolean branch = instruction.opcode().equals("bne") || instruction.opcode().equals("beq");
            if (!instruction.opcode().equals("j") && !branch) {
                continue;
            }
            Integer target = labels.get(instruction.operands().get(branch ? 2 : 0));
            if (target == null || target >= i) {
                continue;
            }
            for (int current = target; current <= i; current++) {
                depths.merge(current, 1, Integer::sum);
            }
        }
        return depths;
    }

    private Set<String> callArgumentSlots(List<String> lines, Region region) {
        Set<String> result = new HashSet<>();
        Set<String> recent = new HashSet<>();
        for (int i = region.start(); i < region.end(); i++) {
            String line = lines.get(i).trim();
            if (MipsAssembly.isLabel(line)) {
                recent.clear();
                continue;
            }
            var parsed = MipsInstruction.parse(line);
            if (parsed.isEmpty()) {
                continue;
            }
            MipsInstruction instruction = parsed.get();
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
        return result;
    }

    private List<Region> findRegions(List<String> lines) {
        List<Integer> starts = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (!MipsAssembly.isLabel(lines.get(i))) {
                continue;
            }
            int next = nextInstruction(lines, i + 1);
            var parsed = next < 0 ? null : MipsInstruction.parse(lines.get(next));
            if (next >= 0 && parsed.isPresent() && parsed.get().opcode().equals("addiu")
                    && parsed.get().operands().get(0).equals("$sp")
                    && parsed.get().operands().get(1).equals("$sp")
                    && parsed.get().operands().get(2).startsWith("-")) {
                starts.add(i);
            }
        }
        List<Region> regions = new ArrayList<>();
        for (int i = 0; i < starts.size(); i++) {
            int start = starts.get(i);
            int end = i + 1 < starts.size() ? starts.get(i + 1) : lines.size();
            int prologue = -1;
            for (int current = start + 1; current < end; current++) {
                if (lines.get(current).trim().equals("move $fp, $sp")) {
                    prologue = current;
                    break;
                }
            }
            if (prologue >= 0) {
                regions.add(new Region(start, end, prologue));
            }
        }
        return regions;
    }

    private int nextInstruction(List<String> lines, int start) {
        for (int i = start; i < lines.size(); i++) {
            if (!lines.get(i).isBlank()) {
                return i;
            }
        }
        return -1;
    }
}
