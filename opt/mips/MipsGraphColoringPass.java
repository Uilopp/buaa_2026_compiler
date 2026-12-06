package opt.mips;

import backend.mips.model.*;
import opt.OptConfig;
import opt.OptPass;
import opt.mips.support.MipsCfg;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 直线叶子函数使用活跃分析与冲突图着色；回边或调用函数回退到保守栈槽提升。
public final class MipsGraphColoringPass implements OptPass<MipsModule> {
    private static final Reg[] SAVED = {
            Reg.S0, Reg.S1, Reg.S2, Reg.S3, Reg.S4, Reg.S5, Reg.S6, Reg.S7
    };
    private static final Reg[] TEMPORARY = {Reg.T3, Reg.T4, Reg.T5, Reg.T6, Reg.T7, Reg.T8};

    private static final class Analysis {
        private final Set<StackSlot> candidates = new HashSet<>();
        private final Map<StackSlot, Integer> scores = new HashMap<>();
        private final Map<StackSlot, Set<StackSlot>> interference = new HashMap<>();
        private final Set<StackSlot> crossesCall = new HashSet<>();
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
        Map<StackSlot, Reg> allocation = color(analysis, function.name().equals("main"));
        if (allocation.isEmpty()) {
            return function;
        }
        Map<Reg, StackSlot> saveSlots = new HashMap<>();
        for (Map.Entry<StackSlot, Reg> entry : allocation.entrySet()) {
            if (entry.getValue().name().startsWith("$s")) {
                saveSlots.putIfAbsent(entry.getValue(), entry.getKey());
            }
        }

        boolean main = function.name().equals("main");
        List<MipsBasicBlock> blocks = new ArrayList<>();
        for (MipsBasicBlock block : function.blocks()) {
            List<MipsInstruction> result = new ArrayList<>();
            for (MipsInstruction instruction : block.instructions()) {
                if (instruction.frameRole() == MipsInstruction.FrameRole.PROLOGUE) {
                    result.add(instruction);
                    if (!main) {
                        appendSavedRegisters(result, saveSlots, false);
                    }
                    continue;
                }
                if (instruction.frameRole() == MipsInstruction.FrameRole.EPILOGUE && !main) {
                    appendSavedRegisters(result, saveSlots, true);
                    result.add(instruction);
                    continue;
                }
                StackSlot slot = instruction.directWordSlot();
                Reg register = slot == null ? null : allocation.get(slot);
                if (register == null) {
                    result.add(instruction);
                    continue;
                }
                Reg operand = instruction.reg(0);
                if (!operand.equals(register)) {
                    result.add(MipsInstruction.of(MipsOpcode.MOVE,
                            instruction.opcode() == MipsOpcode.LW
                                    ? new MipsOperand[]{operand, register}
                                    : new MipsOperand[]{register, operand}));
                }
            }
            blocks.add(block.withInstructions(result));
        }
        return function.withBlocks(blocks);
    }

    private boolean requiresFallback(MipsFunction function) {
        MipsCfg cfg = new MipsCfg(function);
        for (int block = 0; block < function.blocks().size(); block++) {
            for (MipsInstruction instruction : function.blocks().get(block).instructions()) {
                if (instruction.opcode() == MipsOpcode.JAL) {
                    return true;
                }
            }
            for (int target : cfg.successors(block)) {
                if (target <= block) {
                    return true;
                }
            }
        }
        return false;
    }

    private Analysis analyze(MipsFunction function) {
        Analysis result = new Analysis();
        Set<StackSlot> excluded = callArgumentSlots(function);
        int frameSize = function.frameInfo().known()
                ? function.frameInfo().frameSize() : Integer.MAX_VALUE;
        Map<MipsInstruction, Integer> loopDepths = new MipsCfg(function).loopDepths();
        for (MipsBasicBlock block : function.blocks()) {
            for (MipsInstruction instruction : block.instructions()) {
                StackSlot slot = instruction.directWordSlot();
                if (slot == null || excluded.contains(slot) || slot.offset() >= frameSize
                        || instruction.reg(0).equals(Reg.FP) || instruction.reg(0).equals(Reg.RA)) {
                    continue;
                }
                result.candidates.add(slot);
                int depth = loopDepths.getOrDefault(instruction, 0);
                int weight = depth == 0 ? 1 : depth == 1 ? 10 : 100;
                result.scores.merge(slot, weight, Integer::sum);
            }
        }
        for (StackSlot candidate : result.candidates) {
            result.interference.put(candidate, new HashSet<>());
        }

        List<MipsBasicBlock> blocks = function.blocks();
        Map<StackSlot, Integer> slotBlocks = new HashMap<>();
        Set<StackSlot> multipleBlocks = new HashSet<>();
        for (int block = 0; block < blocks.size(); block++) {
            for (MipsInstruction instruction : blocks.get(block).instructions()) {
                StackSlot slot = instruction.directWordSlot();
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
        MipsCfg cfg = new MipsCfg(function);
        Map<Integer, Set<StackSlot>> liveIn = new HashMap<>();
        Map<Integer, Set<StackSlot>> liveOut = new HashMap<>();
        for (int i = 0; i < blocks.size(); i++) {
            liveIn.put(i, new HashSet<>());
            liveOut.put(i, new HashSet<>());
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = blocks.size() - 1; i >= 0; i--) {
                Set<StackSlot> out = new HashSet<>();
                for (int successor : cfg.successors(i)) {
                    out.addAll(liveIn.get(successor));
                }
                Set<StackSlot> in = transfer(blocks.get(i), out, result, null);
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

    private Set<StackSlot> transfer(MipsBasicBlock block, Set<StackSlot> out,
                                    Analysis analysis,
                                    Map<StackSlot, Set<StackSlot>> interference) {
        Set<StackSlot> live = new HashSet<>(out);
        live.retainAll(analysis.candidates);
        List<MipsInstruction> instructions = block.instructions();
        for (int i = instructions.size() - 1; i >= 0; i--) {
            MipsInstruction instruction = instructions.get(i);
            if (instruction.opcode() == MipsOpcode.JAL) {
                analysis.crossesCall.addAll(live);
                continue;
            }
            StackSlot slot = instruction.directWordSlot();
            if (slot == null || !analysis.candidates.contains(slot)) {
                continue;
            }
            if (instruction.opcode() == MipsOpcode.SW) {
                if (interference != null) {
                    for (StackSlot other : live) {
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

    private Map<StackSlot, Reg> color(Analysis analysis, boolean main) {
        Map<StackSlot, Reg> allocation = new LinkedHashMap<>();
        List<StackSlot> ordered = new ArrayList<>(analysis.candidates);
        ordered.sort(Comparator.<StackSlot>comparingInt(slot -> analysis.scores.getOrDefault(slot, 0))
                .reversed().thenComparing(slot -> slot.address().format()));
        for (int pass = 0; pass < 2; pass++) {
            for (StackSlot slot : ordered) {
                boolean crossesCall = analysis.crossesCall.contains(slot);
                if ((pass == 0) != crossesCall || allocation.containsKey(slot)) {
                    continue;
                }
                Set<Reg> used = new HashSet<>();
                for (StackSlot neighbor : analysis.interference.get(slot)) {
                    Reg register = allocation.get(neighbor);
                    if (register != null) {
                        used.add(register);
                    }
                }
                Reg selected = selectRegister(used, crossesCall ? SAVED : TEMPORARY);
                if (selected == null && !crossesCall) {
                    selected = selectRegister(used, SAVED);
                }
                if (selected != null && selected.name().startsWith("$s") && !main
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

    private Reg selectRegister(Set<Reg> used, Reg[] registers) {
        for (Reg register : registers) {
            if (!used.contains(register)) {
                return register;
            }
        }
        return null;
    }

    private void appendSavedRegisters(List<MipsInstruction> output,
                                      Map<Reg, StackSlot> saveSlots, boolean load) {
        for (Reg register : SAVED) {
            StackSlot slot = saveSlots.get(register);
            if (slot != null) {
                output.add(MipsInstruction.of(load ? MipsOpcode.LW : MipsOpcode.SW,
                        register, slot.address()));
            }
        }
    }

    private Set<StackSlot> callArgumentSlots(MipsFunction function) {
        Set<StackSlot> result = new HashSet<>();
        for (MipsBasicBlock block : function.blocks()) {
            Set<StackSlot> recent = new HashSet<>();
            for (MipsInstruction instruction : block.instructions()) {
                if (instruction.opcode() == MipsOpcode.JAL) {
                    result.addAll(recent);
                    recent.clear();
                    continue;
                }
                StackSlot slot = instruction.directWordSlot();
                if (slot != null && instruction.opcode() == MipsOpcode.SW) {
                    recent.add(slot);
                }
            }
        }
        return result;
    }
}
