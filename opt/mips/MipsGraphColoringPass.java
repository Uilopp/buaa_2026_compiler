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

// 直线叶子区域使用活跃分析与冲突图着色；回边或调用区域回退到保守栈槽提升
public final class MipsGraphColoringPass implements OptPass<String> {
    private static final String[] SAVED = {"$s0", "$s1", "$s2", "$s3", "$s4", "$s5", "$s6", "$s7"};
    private static final String[] TEMPORARY = {"$t3", "$t4", "$t5", "$t6", "$t7", "$t8"};

    private record Region(int start, int end, int prologue) {
    }

    private static final class Block {
        private final int start;
        private final int end;
        private final List<Integer> successors = new ArrayList<>();

        private Block(int start, int end) {
            this.start = start;
            this.end = end;
        }
    }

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
        if (requiresFallback(lines, region)) {
            String transformed = new MipsGlobalRegisterPass().run(MipsAssembly.text(
                    lines.subList(region.start(), region.end())), new OptConfig());
            return MipsAssembly.lines(transformed);
        }
        Analysis analysis = analyze(lines, region);
        Map<String, String> allocation = color(analysis,
                lines.get(region.start()).trim().equals("main:"));
        if (allocation.isEmpty()) {
            return new ArrayList<>(lines.subList(region.start(), region.end()));
        }
        Map<String, String> saveSlots = new HashMap<>();
        for (Map.Entry<String, String> entry : allocation.entrySet()) {
            if (entry.getValue().startsWith("$s")) {
                saveSlots.putIfAbsent(entry.getValue(), entry.getKey());
            }
        }

        List<String> result = new ArrayList<>();
        boolean main = lines.get(region.start()).trim().equals("main:");
        for (int i = region.start(); i < region.end(); i++) {
            if (i == region.prologue()) {
                result.add(lines.get(i));
                if (!main) {
                    appendSavedRegisters(result, saveSlots, false);
                }
                continue;
            }
            String line = lines.get(i).trim();
            if (line.equals("move $sp, $fp") && !main) {
                appendSavedRegisters(result, saveSlots, true);
                result.add(lines.get(i));
                continue;
            }
            var parsed = MipsInstruction.parse(line);
            if (parsed.isEmpty()) {
                result.add(lines.get(i));
                continue;
            }
            MipsInstruction instruction = parsed.get();
            String slot = instruction.directWordSlot();
            String register = slot == null ? null : allocation.get(slot);
            if (register == null) {
                result.add(lines.get(i));
                continue;
            }
            String operand = instruction.operands().get(0);
            if (!operand.equals(register)) {
                result.add(new MipsInstruction("move", instruction.opcode().equals("lw")
                        ? List.of(operand, register) : List.of(register, operand)).format());
            }
        }
        return result;
    }

    private boolean requiresFallback(List<String> lines, Region region) {
        Map<String, Integer> labels = new HashMap<>();
        for (int i = region.start(); i < region.end(); i++) {
            if (MipsAssembly.isLabel(lines.get(i))) {
                labels.put(MipsAssembly.labelName(lines.get(i)), i);
            }
        }
        for (int i = region.start(); i < region.end(); i++) {
            var parsed = MipsInstruction.parse(lines.get(i));
            if (parsed.isEmpty()) {
                continue;
            }
            MipsInstruction instruction = parsed.get();
            if (instruction.opcode().equals("jal")) {
                return true;
            }
            if (instruction.opcode().equals("j") || instruction.opcode().equals("bne")
                    || instruction.opcode().equals("beq")) {
                int operand = instruction.opcode().equals("j") ? 0 : 2;
                Integer target = labels.get(instruction.operands().get(operand));
                if (target != null && target < i) {
                    return true;
                }
            }
        }
        return false;
    }

    private Analysis analyze(List<String> lines, Region region) {
        Analysis result = new Analysis();
        Set<String> excluded = callArgumentSlots(lines, region);
        int frameSize = frameSize(lines, region);
        Map<Integer, Integer> loopDepths = loopDepths(lines, region);
        for (int i = region.start(); i < region.end(); i++) {
            var parsed = MipsInstruction.parse(lines.get(i));
            if (parsed.isEmpty()) {
                continue;
            }
            MipsInstruction instruction = parsed.get();
            String slot = instruction.directWordSlot();
            if (slot == null || excluded.contains(slot) || slotOffset(slot) >= frameSize
                    || instruction.operands().get(0).equals("$fp")
                    || instruction.operands().get(0).equals("$ra")) {
                continue;
            }
            result.candidates.add(slot);
            int depth = loopDepths.getOrDefault(i, 0);
            int weight = depth == 0 ? 1 : depth == 1 ? 10 : 100;
            result.scores.merge(slot, weight, Integer::sum);
        }
        for (String candidate : result.candidates) {
            result.interference.put(candidate, new HashSet<>());
        }

        List<Block> blocks = findBlocks(lines, region);
        Map<String, Integer> slotBlocks = new HashMap<>();
        Set<String> multipleBlocks = new HashSet<>();
        for (int block = 0; block < blocks.size(); block++) {
            Block current = blocks.get(block);
            for (int i = current.start + 1; i < current.end; i++) {
                String slot = MipsInstruction.parse(lines.get(i))
                        .map(MipsInstruction::directWordSlot).orElse(null);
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
                for (int successor : blocks.get(i).successors) {
                    out.addAll(liveIn.get(successor));
                }
                Set<String> in = transfer(lines, blocks.get(i), out, result, null);
                if (!out.equals(liveOut.get(i)) || !in.equals(liveIn.get(i))) {
                    liveOut.put(i, out);
                    liveIn.put(i, in);
                    changed = true;
                }
            }
        }
        for (int i = 0; i < blocks.size(); i++) {
            transfer(lines, blocks.get(i), liveOut.get(i), result, result.interference);
        }
        return result;
    }

    private Set<String> transfer(List<String> lines, Block block, Set<String> out,
                                 Analysis analysis, Map<String, Set<String>> interference) {
        Set<String> live = new HashSet<>(out);
        live.retainAll(analysis.candidates);
        for (int i = block.end - 1; i > block.start; i--) {
            var parsed = MipsInstruction.parse(lines.get(i));
            if (parsed.isEmpty()) {
                continue;
            }
            MipsInstruction instruction = parsed.get();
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

    private void appendSavedRegisters(List<String> output, Map<String, String> saveSlots, boolean load) {
        for (String register : SAVED) {
            String slot = saveSlots.get(register);
            if (slot != null) {
                output.add(new MipsInstruction(load ? "lw" : "sw", List.of(register, slot)).format());
            }
        }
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

    private List<Block> findBlocks(List<String> lines, Region region) {
        List<Integer> labels = new ArrayList<>();
        for (int i = region.start(); i < region.end(); i++) {
            if (MipsAssembly.isLabel(lines.get(i))) {
                labels.add(i);
            }
        }
        List<Block> blocks = new ArrayList<>();
        Map<String, Integer> indices = new HashMap<>();
        for (int i = 0; i < labels.size(); i++) {
            int start = labels.get(i);
            int end = i + 1 < labels.size() ? labels.get(i + 1) : region.end();
            indices.put(MipsAssembly.labelName(lines.get(start)), i);
            blocks.add(new Block(start, end));
        }
        for (int i = 0; i < blocks.size(); i++) {
            Block block = blocks.get(i);
            int last = lastInstruction(lines, block);
            int previous = previousInstruction(lines, block, last);
            if (last < 0) {
                if (i + 1 < blocks.size()) {
                    block.successors.add(i + 1);
                }
                continue;
            }
            var parsed = MipsInstruction.parse(lines.get(last));
            if (parsed.isEmpty()) {
                continue;
            }
            MipsInstruction instruction = parsed.get();
            if (instruction.opcode().equals("jr")) {
                continue;
            }
            if (instruction.opcode().equals("j")) {
                addSuccessor(block, indices, instruction.operands().get(0));
                if (previous >= 0) {
                    MipsInstruction.parse(lines.get(previous)).filter(MipsGraphColoringPass::isBranch)
                            .ifPresent(branch -> addSuccessor(block, indices, branch.operands().get(2)));
                }
                continue;
            }
            if (isBranch(instruction)) {
                addSuccessor(block, indices, instruction.operands().get(2));
            }
            if (i + 1 < blocks.size()) {
                block.successors.add(i + 1);
            }
        }
        return blocks;
    }

    private static boolean isBranch(MipsInstruction instruction) {
        return instruction.opcode().equals("bne") || instruction.opcode().equals("beq");
    }

    private void addSuccessor(Block block, Map<String, Integer> indices, String target) {
        Integer successor = indices.get(target);
        if (successor != null && !block.successors.contains(successor)) {
            block.successors.add(successor);
        }
    }

    private int lastInstruction(List<String> lines, Block block) {
        for (int i = block.end - 1; i > block.start; i--) {
            if (MipsInstruction.parse(lines.get(i)).isPresent()) {
                return i;
            }
        }
        return -1;
    }

    private int previousInstruction(List<String> lines, Block block, int before) {
        for (int i = before - 1; i > block.start; i--) {
            if (MipsInstruction.parse(lines.get(i)).isPresent()) {
                return i;
            }
        }
        return -1;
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

    private int frameSize(List<String> lines, Region region) {
        int next = nextInstruction(lines, region.start() + 1);
        if (next >= 0) {
            var parsed = MipsInstruction.parse(lines.get(next));
            if (parsed.isPresent() && parsed.get().opcode().equals("addiu")) {
                return -Integer.parseInt(parsed.get().operands().get(2));
            }
        }
        return Integer.MAX_VALUE;
    }

    private int slotOffset(String slot) {
        int left = slot.indexOf('(');
        return left < 0 ? Integer.MAX_VALUE : Integer.parseInt(slot.substring(0, left));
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
