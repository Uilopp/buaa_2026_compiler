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

// 将高频虚拟栈槽提升到被调用者保存寄存器，入口保存并在返回点恢复。
public final class MipsGlobalRegisterPass implements OptPass<MipsModule> {
    private static final Reg[] REGISTERS = {
            Reg.S0, Reg.S1, Reg.S2, Reg.S3, Reg.S4, Reg.S5, Reg.S6, Reg.S7
    };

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
        Set<StackSlot> excluded = callArgumentSlots(function);
        Map<StackSlot, Integer> scores = scoreSlots(function, excluded);
        List<Map.Entry<StackSlot, Integer>> candidates = new ArrayList<>(scores.entrySet());
        candidates.sort(Map.Entry.<StackSlot, Integer>comparingByValue(Comparator.reverseOrder())
                .thenComparing(Map.Entry.comparingByKey(Comparator.comparing((StackSlot slot) -> slot.address().format()))));
        Map<StackSlot, Reg> allocation = new LinkedHashMap<>();
        for (Map.Entry<StackSlot, Integer> candidate : candidates) {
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
                if (instruction.frameRole() == MipsInstruction.FrameRole.PROLOGUE) {
                    result.add(instruction);
                    if (!main) {
                        appendSavedRegisters(result, allocation, false);
                    }
                    continue;
                }
                if (instruction.frameRole() == MipsInstruction.FrameRole.EPILOGUE && !main) {
                    appendSavedRegisters(result, allocation, true);
                    result.add(instruction);
                    continue;
                }
                Reg register = allocation.get(instruction.directWordSlot());
                if (register == null) {
                    result.add(instruction);
                    continue;
                }
                if (instruction.opcode() == MipsOpcode.LW) {
                    if (!instruction.reg(0).equals(register)) {
                        result.add(MipsInstruction.of(MipsOpcode.MOVE, instruction.reg(0), register));
                    }
                } else if (!instruction.reg(0).equals(register)) {
                    result.add(MipsInstruction.of(MipsOpcode.MOVE, register, instruction.reg(0)));
                }
            }
            blocks.add(block.withInstructions(result));
        }
        return function.withBlocks(blocks);
    }

    private void appendSavedRegisters(List<MipsInstruction> output,
                                      Map<StackSlot, Reg> allocation, boolean load) {
        for (Map.Entry<StackSlot, Reg> entry : allocation.entrySet()) {
            if (!entry.getValue().name().startsWith("$t")) {
                output.add(MipsInstruction.of(load ? MipsOpcode.LW : MipsOpcode.SW,
                        entry.getValue(), entry.getKey().address()));
            }
        }
    }

    private void extendCallFreeAllocation(MipsFunction function, Map<StackSlot, Integer> scores,
                                          Set<StackSlot> excluded, Map<StackSlot, Reg> allocation) {
        Reg[] available = {Reg.T3, Reg.T4, Reg.T5, Reg.T6, Reg.T7, Reg.T8};
        Map<StackSlot, Integer> slotBlocks = new HashMap<>();
        Set<StackSlot> multipleBlocks = new HashSet<>();
        Set<Integer> callBlocks = new HashSet<>();
        for (int block = 0; block < function.blocks().size(); block++) {
            for (MipsInstruction instruction : function.blocks().get(block).instructions()) {
                if (instruction.opcode() == MipsOpcode.JAL) {
                    callBlocks.add(block);
                }
                StackSlot slot = instruction.directWordSlot();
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
            List<Map.Entry<StackSlot, Integer>> candidates = new ArrayList<>();
            for (Map.Entry<StackSlot, Integer> entry : slotBlocks.entrySet()) {
                if (entry.getValue() == currentBlock && !multipleBlocks.contains(entry.getKey())
                        && !allocation.containsKey(entry.getKey())
                        && scores.getOrDefault(entry.getKey(), 0) >= 5) {
                    candidates.add(Map.entry(entry.getKey(), scores.get(entry.getKey())));
                }
            }
            candidates.sort(Map.Entry.<StackSlot, Integer>comparingByValue(Comparator.reverseOrder())
                    .thenComparing(Map.Entry.comparingByKey(Comparator.comparing((StackSlot slot) -> slot.address().format()))));
            int assigned = 0;
            for (Map.Entry<StackSlot, Integer> candidate : candidates) {
                if (assigned >= available.length) {
                    break;
                }
                allocation.put(candidate.getKey(), available[assigned++]);
            }
        }
    }

    private Map<StackSlot, Integer> scoreSlots(MipsFunction function, Set<StackSlot> excluded) {
        Map<MipsInstruction, Integer> loopDepths = new MipsCfg(function).loopDepths();
        Map<StackSlot, Integer> scores = new HashMap<>();
        for (MipsBasicBlock block : function.blocks()) {
            for (MipsInstruction instruction : block.instructions()) {
                StackSlot slot = instruction.directWordSlot();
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
