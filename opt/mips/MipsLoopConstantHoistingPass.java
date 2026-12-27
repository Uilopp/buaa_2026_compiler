package opt.mips;

import backend.mips.model.MipsBasicBlock;
import backend.mips.model.MipsFunction;
import backend.mips.model.MipsInstruction;
import backend.mips.model.MipsModule;
import backend.mips.model.MipsOpcode;
import backend.mips.model.Reg;
import opt.OptPass;
import opt.mips.support.MipsCfg;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 将最内层循环中仅用于 SLT 的常量装入提到入口。$k0/$k1 不参与分配，
// 且循环内有调用或系统调用时不做外提，因此无需扩展现有活跃性分析。
public final class MipsLoopConstantHoistingPass
        implements OptPass<MipsModule, MipsPassContext> {
    private static final List<Reg> INVARIANT_REGISTERS = List.of(Reg.K0, Reg.K1);

    @Override
    public String name() {
        return "MIPS 循环常量外提";
    }

    @Override
    public MipsModule run(MipsModule input, MipsPassContext context) {
        List<MipsFunction> functions = new ArrayList<>();
        boolean changed = false;
        for (MipsFunction function : input.functions()) {
            MipsFunction next = hoist(function);
            changed |= next != function;
            functions.add(next);
        }
        return changed ? input.withFunctions(functions) : input;
    }

    private MipsFunction hoist(MipsFunction function) {
        MipsCfg cfg = new MipsCfg(function);
        List<MipsCfg.Loop> loops = new ArrayList<>(cfg.naturalLoops());
        loops.removeIf(loop -> hasNestedLoop(loop, cfg.naturalLoops()));
        if (loops.isEmpty()) {
            return function;
        }

        List<List<MipsInstruction>> instructions = new ArrayList<>();
        for (MipsBasicBlock block : function.blocks()) {
            instructions.add(new ArrayList<>(block.instructions()));
        }
        Map<Integer, List<Initializer>> initializers = new HashMap<>();
        boolean changed = false;
        for (MipsCfg.Loop loop : loops) {
            List<Initializer> loopInitializers = rewriteLoop(loop, instructions, cfg);
            for (Initializer initializer : loopInitializers) {
                initializers.computeIfAbsent(initializer.predecessor(), ignored -> new ArrayList<>())
                        .add(initializer);
            }
            changed |= !loopInitializers.isEmpty();
        }
        if (!changed) {
            return function;
        }

        for (Map.Entry<Integer, List<Initializer>> entry : initializers.entrySet()) {
            List<MipsInstruction> predecessor = instructions.get(entry.getKey());
            int insertion = !predecessor.isEmpty()
                    && predecessor.get(predecessor.size() - 1).isControlBoundary()
                    ? predecessor.size() - 1 : predecessor.size();
            for (Initializer initializer : entry.getValue()) {
                predecessor.add(insertion++, MipsInstruction.of(MipsOpcode.LI,
                        initializer.register(), new backend.mips.model.Imm(initializer.value())));
            }
        }
        List<MipsBasicBlock> blocks = new ArrayList<>();
        for (int i = 0; i < function.blocks().size(); i++) {
            blocks.add(function.blocks().get(i).withInstructions(instructions.get(i)));
        }
        return function.withBlocks(blocks);
    }

    private List<Initializer> rewriteLoop(MipsCfg.Loop loop,
                                         List<List<MipsInstruction>> blocks, MipsCfg cfg) {
        if (loop.blocks().stream().flatMap(block -> blocks.get(block).stream())
                .anyMatch(this::mayClobberInvariantRegister)) {
            return List.of();
        }
        List<Integer> predecessors = new ArrayList<>();
        for (int predecessor : cfg.predecessors(loop.header())) {
            if (!loop.blocks().contains(predecessor)) {
                predecessors.add(predecessor);
            }
        }
        if (predecessors.isEmpty()) {
            return List.of();
        }

        Map<Reg, Integer> candidates = new LinkedHashMap<>();
        Set<Reg> rejected = new HashSet<>();
        for (int block : loop.blocks()) {
            List<MipsInstruction> body = blocks.get(block);
            for (int i = 0; i + 1 < body.size(); i++) {
                Match match = match(body, i);
                if (match == null) {
                    continue;
                }
                Integer previous = candidates.putIfAbsent(match.constantRegister(), match.value());
                if (previous != null && previous != match.value()) {
                    rejected.add(match.constantRegister());
                }
            }
        }
        candidates.keySet().removeAll(rejected);
        Map<Reg, Initializer> hoisted = new LinkedHashMap<>();
        for (Map.Entry<Reg, Integer> candidate : candidates.entrySet()) {
            if (hoisted.size() == INVARIANT_REGISTERS.size()) {
                break;
            }
            Reg invariant = INVARIANT_REGISTERS.get(hoisted.size());
            hoisted.put(candidate.getKey(), new Initializer(invariant, candidate.getValue(), -1));
        }
        if (hoisted.isEmpty()) {
            return List.of();
        }

        for (int block : loop.blocks()) {
            List<MipsInstruction> body = blocks.get(block);
            for (int i = 0; i < body.size(); i++) {
                Match match = i + 1 < body.size() ? match(body, i) : null;
                Initializer replacement = match == null ? null : hoisted.get(match.constantRegister());
                if (replacement == null) {
                    continue;
                }
                body.set(i + 1, replace(match.compare(), match.constantRegister(), replacement.register()));
                body.remove(i);
                i--;
            }
        }
        List<Initializer> result = new ArrayList<>();
        for (int predecessor : predecessors) {
            for (Initializer initializer : hoisted.values()) {
                result.add(new Initializer(initializer.register(), initializer.value(), predecessor));
            }
        }
        return result;
    }

    private Match match(List<MipsInstruction> instructions, int index) {
        MipsInstruction load = instructions.get(index);
        MipsInstruction compare = instructions.get(index + 1);
        if (load.opcode() != MipsOpcode.LI || compare.opcode() != MipsOpcode.SLT) {
            return null;
        }
        Reg constant = load.reg(0);
        boolean left = compare.reg(1).equals(constant);
        boolean right = compare.reg(2).equals(constant);
        return left == right ? null : new Match(constant, load.imm(1).value(), compare);
    }

    private MipsInstruction replace(MipsInstruction compare, Reg from, Reg to) {
        if (compare.reg(1).equals(from)) {
            return compare.withOperand(1, to);
        }
        return compare.withOperand(2, to);
    }

    private boolean mayClobberInvariantRegister(MipsInstruction instruction) {
        return instruction.opcode() == MipsOpcode.JAL || instruction.opcode() == MipsOpcode.SYSCALL
                || instruction.writeRegisters().contains(Reg.K0)
                || instruction.writeRegisters().contains(Reg.K1);
    }

    private boolean hasNestedLoop(MipsCfg.Loop candidate, List<MipsCfg.Loop> loops) {
        return loops.stream().anyMatch(other -> other != candidate
                && other.blocks().size() < candidate.blocks().size()
                && candidate.blocks().containsAll(other.blocks()));
    }

    private record Match(Reg constantRegister, int value, MipsInstruction compare) {
    }

    private record Initializer(Reg register, int value, int predecessor) {
    }
}
