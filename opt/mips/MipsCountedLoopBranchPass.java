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
import java.util.List;
import java.util.Map;
import java.util.Set;

// 旋转后的计数循环在回边前按 ±1 更新 i，再与边界比较。
// 首次进入已通过头判断；沿续行边，更新前必严格位于边界内侧，单位更新后
// “仍在循环内”恰好等价于“尚未等于边界”，一次 bne 即可完成判断。
public final class MipsCountedLoopBranchPass
        implements OptPass<MipsModule, MipsPassContext> {
    @Override
    public String name() {
        return "MIPS 计数循环分支合并";
    }

    @Override
    public MipsModule run(MipsModule input, MipsPassContext context) {
        List<MipsFunction> functions = new ArrayList<>();
        boolean changed = false;
        for (MipsFunction function : input.functions()) {
            MipsFunction next = simplify(function);
            changed |= next != function;
            functions.add(next);
        }
        return changed ? input.withFunctions(functions) : input;
    }

    private MipsFunction simplify(MipsFunction function) {
        MipsCfg cfg = new MipsCfg(function);
        if (cfg.naturalLoops().isEmpty()) {
            return function;
        }
        List<List<MipsInstruction>> bodies = new ArrayList<>();
        for (MipsBasicBlock block : function.blocks()) {
            bodies.add(new ArrayList<>(block.instructions()));
        }
        Map<Integer, Set<Reg>> liveOut = liveOut(cfg, bodies);
        boolean changed = false;
        for (MipsCfg.Loop loop : cfg.naturalLoops()) {
            for (int block : loop.blocks()) {
                changed |= simplifyBlock(function, cfg, bodies, liveOut, loop, block);
            }
        }
        if (!changed) {
            return function;
        }
        List<MipsBasicBlock> blocks = new ArrayList<>();
        for (int i = 0; i < function.blocks().size(); i++) {
            blocks.add(function.blocks().get(i).withInstructions(bodies.get(i)));
        }
        return function.withBlocks(blocks);
    }

    private boolean simplifyBlock(MipsFunction function,
                                  MipsCfg cfg,
                                  List<List<MipsInstruction>> bodies,
                                  Map<Integer, Set<Reg>> liveOut,
                                  MipsCfg.Loop loop, int block) {
        if (loop.blocks().size() != 1 || !loop.latches().contains(loop.header())) {
            return false;
        }
        List<MipsInstruction> code = bodies.get(block);
        String label = function.blocks().get(block).label();
        boolean changed = false;
        for (int i = 0; i + 1 < code.size(); i++) {
            MipsInstruction compare = code.get(i);
            MipsInstruction branch = code.get(i + 1);
            if ((compare.opcode() == MipsOpcode.SLT || compare.opcode() == MipsOpcode.SLTU)
                    && branch.opcode() == MipsOpcode.BEQ
                    && branch.reg(0).equals(compare.reg(0))
                    && branch.reg(1).equals(Reg.ZERO)
                    && branch.label(2).name().equals(label)
                    && !liveAfter(code, i + 1, liveOut.get(block)).contains(compare.reg(0))) {
                Reg index = null;
                Reg bound = null;
                int delta = 0;
                if (incrementedByOneImmediatelyBefore(code, i, compare.reg(2)) == 1) {
                    index = compare.reg(2);
                    bound = compare.reg(1);
                    delta = 1;
                } else if (incrementedByOneImmediatelyBefore(code, i, compare.reg(1)) == -1) {
                    index = compare.reg(1);
                    bound = compare.reg(2);
                    delta = -1;
                }
                if (index != null) {
                    initializePredecessors(cfg, bodies, block, bound, delta);
                    code.set(i + 1, MipsInstruction.of(MipsOpcode.BNE,
                            index, Reg.FP, branch.label(2)));
                    code.remove(i);
                    i--;
                    changed = true;
                }
                continue;
            }
            if ((compare.opcode() != MipsOpcode.SLT && compare.opcode() != MipsOpcode.SLTU)
                    || branch.opcode() != MipsOpcode.BNE
                    || !branch.reg(0).equals(compare.reg(0))
                    || !branch.reg(1).equals(Reg.ZERO)
                    || !branch.label(2).name().equals(label)
                    || liveAfter(code, i + 1, liveOut.get(block)).contains(compare.reg(0))) {
                continue;
            }
            Reg index;
            Reg bound;
            if (incrementedByOneImmediatelyBefore(code, i, compare.reg(1)) == 1) {
                index = compare.reg(1);
                bound = compare.reg(2);
            } else if (incrementedByOneImmediatelyBefore(code, i, compare.reg(2)) == -1) {
                index = compare.reg(2);
                bound = compare.reg(1);
            } else {
                continue;
            }
            code.set(i + 1, MipsInstruction.of(MipsOpcode.BNE,
                    index, bound, branch.label(2)));
            code.remove(i);
            i--;
            changed = true;
        }
        return changed;
    }

    private void initializePredecessors(MipsCfg cfg, List<List<MipsInstruction>> bodies,
                                        int header, Reg bound, int delta) {
        MipsInstruction initializer = MipsInstruction.of(MipsOpcode.ADDIU,
                Reg.FP, bound, new backend.mips.model.Imm(delta));
        for (int predecessor : cfg.predecessors(header)) {
            if (predecessor == header) {
                continue;
            }
            List<MipsInstruction> code = bodies.get(predecessor);
            int insertion = !code.isEmpty() && code.get(code.size() - 1).isControlBoundary()
                    ? code.size() - 1 : code.size();
            code.add(insertion, initializer);
        }
    }

    private int incrementedByOneImmediatelyBefore(List<MipsInstruction> code,
                                                   int compareIndex, Reg index) {
        for (int i = compareIndex - 1; i >= 0; i--) {
            MipsInstruction instruction = code.get(i);
            if (instruction.writeRegisters().contains(index)) {
                return instruction.opcode() == MipsOpcode.ADDIU
                        && instruction.reg(0).equals(index)
                        && instruction.reg(1).equals(index)
                        ? instruction.imm(2).value() : 0;
            }
            if (instruction.isControlBoundary()) {
                return 0;
            }
        }
        return 0;
    }

    // 标准的机器寄存器活跃性。删除比较定义前，确认结果在分支之后没有读者。
    private Map<Integer, Set<Reg>> liveOut(MipsCfg cfg, List<List<MipsInstruction>> bodies) {
        int count = bodies.size();
        List<Set<Reg>> uses = new ArrayList<>();
        List<Set<Reg>> definitions = new ArrayList<>();
        for (List<MipsInstruction> code : bodies) {
            Set<Reg> use = new HashSet<>();
            Set<Reg> definition = new HashSet<>();
            for (MipsInstruction instruction : code) {
                for (Reg register : instruction.readRegisters()) {
                    if (!definition.contains(register)) {
                        use.add(register);
                    }
                }
                definition.addAll(instruction.writeRegisters());
            }
            uses.add(use);
            definitions.add(definition);
        }
        List<Set<Reg>> liveIn = new ArrayList<>();
        Map<Integer, Set<Reg>> liveOut = new HashMap<>();
        for (int i = 0; i < count; i++) {
            liveIn.add(new HashSet<>());
            liveOut.put(i, new HashSet<>());
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int block = count - 1; block >= 0; block--) {
                Set<Reg> out = new HashSet<>();
                for (int successor : cfg.successors(block)) {
                    out.addAll(liveIn.get(successor));
                }
                Set<Reg> survivingOut = new HashSet<>(out);
                survivingOut.removeAll(definitions.get(block));
                Set<Reg> in = new HashSet<>(uses.get(block));
                in.addAll(survivingOut);
                if (!out.equals(liveOut.get(block)) || !in.equals(liveIn.get(block))) {
                    changed = true;
                    liveOut.put(block, out);
                    liveIn.set(block, in);
                }
            }
        }
        return liveOut;
    }

    private Set<Reg> liveAfter(List<MipsInstruction> code, int instructionIndex,
                               Set<Reg> blockLiveOut) {
        Set<Reg> live = new HashSet<>(blockLiveOut);
        for (int i = code.size() - 1; i > instructionIndex; i--) {
            MipsInstruction instruction = code.get(i);
            live.removeAll(instruction.writeRegisters());
            live.addAll(instruction.readRegisters());
        }
        return live;
    }
}
