package opt.mips;

import backend.mips.model.Imm;
import backend.mips.model.LabelRef;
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

// 对只有一个基本块的旋转循环做分组展开。循环先执行不到一组的尾迭代，
// 再以 FACTOR 次无中间判断的迭代为一组；因此行程无需是编译期常量。
public final class MipsLoopUnrollingPass implements OptPass<MipsModule, MipsPassContext> {
    private static final int FACTOR = 32;
    private static final int MAX_LOOPS_PER_FUNCTION = 4;
    private static final int MAX_PREFIX = 12;
    // 固定帧已改用 sp 寻址，fp 在本编译器的所有函数中不再承载状态，可直接作为组计数器。
    private static final List<Reg> SCRATCH = List.of(
            Reg.FP, Reg.K1, Reg.T9, Reg.T8, Reg.V1, Reg.A3, Reg.A2, Reg.A1, Reg.A0,
            Reg.T7, Reg.T6, Reg.T5, Reg.T4, Reg.T3, Reg.T2, Reg.T1, Reg.T0);

    @Override
    public String name() {
        return "MIPS 运行时余数分组展开";
    }

    @Override
    public MipsModule run(MipsModule input, MipsPassContext context) {
        List<MipsFunction> functions = new ArrayList<>();
        boolean changed = false;
        for (MipsFunction function : input.functions()) {
            MipsFunction current = function;
            for (int loop = 0; loop < MAX_LOOPS_PER_FUNCTION; loop++) {
                MipsFunction next = unrollFirst(current);
                if (next == current) {
                    break;
                }
                current = next;
                changed = true;
            }
            functions.add(current);
        }
        return changed ? input.withFunctions(functions) : input;
    }

    private MipsFunction unrollFirst(MipsFunction function) {
        MipsCfg cfg = new MipsCfg(function);
        LiveSets live = liveSets(function, cfg);
        List<MipsBasicBlock> blocks = new ArrayList<>(function.blocks());
        Set<String> labels = new HashSet<>();
        blocks.forEach(block -> labels.add(block.label()));
        for (int blockIndex = 0; blockIndex < blocks.size(); blockIndex++) {
            MipsBasicBlock block = blocks.get(blockIndex);
            if (block.label().contains("__unroll_")) {
                continue;
            }
            List<Reg> scratch = freeScratch(block.instructions(), live.liveIn.get(blockIndex));
            if (scratch.size() < 2) {
                continue;
            }
            Induction induction = induction(block.instructions(), block.label());
            if (induction == null || induction.prefixEnd() > MAX_PREFIX) {
                continue;
            }
            boolean safe = true;
            for (int i = 0; i < induction.prefixEnd(); i++) {
                MipsInstruction instruction = block.instructions().get(i);
                if (instruction.isControlBoundary()
                        || instruction.writeRegisters().contains(induction.bound())) {
                    safe = false;
                    break;
                }
            }
            if (!safe) {
                continue;
            }
            boolean controlOnly = true;
            for (int successor : cfg.successors(blockIndex)) {
                if (successor != blockIndex
                        && live.liveIn.get(successor).contains(induction.index())) {
                    controlOnly = false;
                }
            }
            for (int i = 0; controlOnly && i < induction.prefixEnd(); i++) {
                if (i != induction.update()
                        && block.instructions().get(i).readRegisters().contains(induction.index())) {
                    controlOnly = false;
                }
            }
            String base = block.label() + "__unroll";
            String tailLabel = unique(base + "_tail", labels);
            labels.add(tailLabel);
            String mainLabel = unique(base + "_main", labels);
            labels.add(mainLabel);
            String bodyLabel = unique(base + "_body", labels);
            Reg remaining = scratch.get(0);
            Reg count = scratch.get(1);
            int stepSize = Math.abs(induction.step());
            if (stepSize != 1 && scratch.size() < 3) {
                continue;
            }
            List<MipsInstruction> prefix = block.instructions().subList(0, induction.prefixEnd());
            List<MipsInstruction> bodyPrefix = new ArrayList<>(copy(prefix));
            if (controlOnly) {
                bodyPrefix.remove(induction.update());
            }
            List<MipsInstruction> originalTail = block.instructions().subList(
                    induction.prefixEnd(), block.instructions().size());
            String exit = originalTail.get(originalTail.size() - 1).label(0).name();
            List<MipsInstruction> collapsed = controlOnly && bodyPrefix.isEmpty() ? List.of()
                    : controlOnly && bodyPrefix.size() == 1
                    ? collapse(bodyPrefix.get(0), remaining) : null;

            List<MipsInstruction> prepare = new ArrayList<>();
            prepare.add(induction.step() > 0
                    ? MipsInstruction.of(MipsOpcode.SUBU, remaining, induction.bound(), induction.index())
                    : MipsInstruction.of(MipsOpcode.SUBU, remaining, induction.index(), induction.bound()));
            if (stepSize != 1) {
                Reg divisor = scratch.get(2);
                prepare.add(MipsInstruction.of(MipsOpcode.LI, divisor, new Imm(stepSize)));
                prepare.add(MipsInstruction.of(MipsOpcode.ADDIU, remaining, remaining,
                        new Imm(stepSize - 1)));
                prepare.add(MipsInstruction.of(MipsOpcode.DIVU, remaining, divisor));
                prepare.add(MipsInstruction.of(MipsOpcode.MFLO, remaining));
            }
            prepare.add(MipsInstruction.of(MipsOpcode.ANDI, count, remaining, new Imm(FACTOR - 1)));
            prepare.add(MipsInstruction.of(MipsOpcode.BEQ, count, Reg.ZERO, new LabelRef(mainLabel)));

            List<MipsInstruction> scalar = new ArrayList<>();
            scalar.addAll(copy(bodyPrefix));
            scalar.add(MipsInstruction.of(MipsOpcode.ADDIU, count, count, new Imm(-1)));
            scalar.add(MipsInstruction.of(MipsOpcode.BNE, count, Reg.ZERO, new LabelRef(tailLabel)));

            List<MipsInstruction> grouped = new ArrayList<>();
            List<MipsInstruction> groupedCheck = new ArrayList<>();
            if (controlOnly) {
                groupedCheck.add(MipsInstruction.of(MipsOpcode.SRL, count, remaining,
                        new Imm(Integer.numberOfTrailingZeros(FACTOR))));
                groupedCheck.add(MipsInstruction.of(MipsOpcode.BEQ, count, Reg.ZERO,
                        new LabelRef(exit)));
            } else {
                int tailBranch = originalTail.size() - 2;
                if (originalTail.get(tailBranch).reg(1).equals(Reg.ZERO)
                        && originalTail.size() == 3) {
                    groupedCheck.addAll(copy(originalTail.subList(0, tailBranch)));
                    MipsInstruction condition = originalTail.get(tailBranch);
                    groupedCheck.add(MipsInstruction.of(MipsOpcode.BEQ, condition.reg(0), Reg.ZERO,
                            new LabelRef(exit)));
                } else {
                    groupedCheck.add(MipsInstruction.of(MipsOpcode.BEQ, induction.index(),
                            induction.bound(), new LabelRef(exit)));
                }
            }
            if (controlOnly && collapsed != null) {
                // 分组体只剩递推；它的整段效果可一次算出，无需再逐组倒计数。
                if (!bodyPrefix.isEmpty()) {
                    groupedCheck.addAll(foldGroups(bodyPrefix.get(0), remaining, count));
                }
                groupedCheck.add(MipsInstruction.of(MipsOpcode.J, new LabelRef(exit)));
                blocks.set(blockIndex, block.withInstructions(prepare));
                blocks.add(blockIndex + 1, new MipsBasicBlock(tailLabel, scalar));
                blocks.add(blockIndex + 2, new MipsBasicBlock(mainLabel, groupedCheck));
                return function.withBlocks(blocks);
            }
            if (collapsed == null) {
                for (int copy = 0; copy < FACTOR; copy++) {
                    grouped.addAll(copy(bodyPrefix));
                }
            }
            if (controlOnly) {
                grouped.add(MipsInstruction.of(MipsOpcode.ADDIU, count, count, new Imm(-1)));
                grouped.add(MipsInstruction.of(MipsOpcode.BNE, count, Reg.ZERO,
                        new LabelRef(bodyLabel)));
                grouped.add(MipsInstruction.of(MipsOpcode.J, new LabelRef(exit)));
            } else {
                grouped.addAll(retarget(copy(originalTail), originalTail.size() - 2, bodyLabel));
            }

            blocks.set(blockIndex, block.withInstructions(prepare));
            blocks.add(blockIndex + 1, new MipsBasicBlock(tailLabel, scalar));
            blocks.add(blockIndex + 2, new MipsBasicBlock(mainLabel, groupedCheck));
            blocks.add(blockIndex + 3, new MipsBasicBlock(bodyLabel, grouped));
            return function.withBlocks(blocks);
        }
        return function;
    }

    private Induction induction(List<MipsInstruction> code, String header) {
        if (code.size() < 3 || code.get(code.size() - 1).opcode() != MipsOpcode.J) {
            return null;
        }
        int branchIndex = code.size() - 2;
        MipsInstruction branch = code.get(branchIndex);
        if (branch.opcode() != MipsOpcode.BNE || !branch.branchTarget().name().equals(header)) {
            return null;
        }
        int compare = branchIndex - 1;
        if (compare >= 0 && (code.get(compare).opcode() == MipsOpcode.SLT
                || code.get(compare).opcode() == MipsOpcode.SLTU)
                && code.get(compare).reg(0).equals(branch.reg(0))) {
            Induction induction = unitUpdate(code, compare, code.get(compare).reg(1),
                    code.get(compare).reg(2), compare, 1);
            induction = induction != null ? induction : unitUpdate(code, compare,
                    code.get(compare).reg(2), code.get(compare).reg(1), compare, -1);
            if (induction != null) {
                return induction;
            }
        }
        Induction induction = unitUpdate(code, branchIndex, branch.reg(0), branch.reg(1),
                branchIndex, 0);
        return induction != null ? induction : unitUpdate(code, branchIndex,
                branch.reg(1), branch.reg(0), branchIndex, 0);
    }

    private Induction unitUpdate(List<MipsInstruction> code, int end, Reg index, Reg bound,
                                 int prefixEnd, int requiredStep) {
        int writes = 0;
        int step = 0;
        int update = -1;
        for (int i = 0; i < end; i++) {
            MipsInstruction instruction = code.get(i);
            if (!instruction.writeRegisters().contains(index)) {
                continue;
            }
            writes++;
            if (instruction.opcode() == MipsOpcode.ADDIU && instruction.reg(0).equals(index)
                    && instruction.reg(1).equals(index)
                    && instruction.imm(2).value() != 0) {
                step = instruction.imm(2).value();
                update = i;
            }
        }
        if (writes != 1 || step == 0 || index.equals(bound)
                || requiredStep > 0 && step <= 0 || requiredStep < 0 && step >= 0) {
            return null;
        }
        return new Induction(index, bound, step, prefixEnd, update);
    }

    private List<Reg> freeScratch(List<MipsInstruction> code, Set<Reg> liveIn) {
        Set<Reg> used = new HashSet<>();
        for (MipsInstruction instruction : code) {
            used.addAll(instruction.readRegisters());
            used.addAll(instruction.writeRegisters());
        }
        List<Reg> result = new ArrayList<>();
        for (Reg register : SCRATCH) {
            if (!used.contains(register) && !liveIn.contains(register)) {
                result.add(register);
            }
        }
        return result;
    }

    private List<MipsInstruction> copy(List<MipsInstruction> code) {
        List<MipsInstruction> result = new ArrayList<>();
        for (MipsInstruction instruction : code) {
            result.add(new MipsInstruction(instruction.opcode(), instruction.operands(),
                    instruction.frameRole()));
        }
        return result;
    }

    // 分组循环退出时 remaining 仍是总行程，count 已归零，可复用二者计算整段递推的闭式。
    private List<MipsInstruction> foldGroups(MipsInstruction instruction, Reg remaining, Reg count) {
        MipsOpcode op = instruction.opcode();
        Reg destination = instruction.writeRegisters().get(0);
        int log = Integer.numberOfTrailingZeros(FACTOR);
        if (op == MipsOpcode.ADDIU && instruction.reg(0).equals(instruction.reg(1))) {
            return List.of(
                    MipsInstruction.of(MipsOpcode.SRL, remaining, remaining, new Imm(log)),
                    MipsInstruction.of(MipsOpcode.SLL, count, remaining, new Imm(log)),
                    MipsInstruction.of(MipsOpcode.LI, remaining, new Imm(instruction.imm(2).value())),
                    MipsInstruction.of(MipsOpcode.MULT, count, remaining),
                    MipsInstruction.of(MipsOpcode.MFLO, remaining),
                    MipsInstruction.of(MipsOpcode.ADDU, destination, destination, remaining));
        }
        if (op == MipsOpcode.XOR && instruction.reg(0).equals(instruction.reg(1))
                && instruction.reg(0).equals(instruction.reg(2))) {
            return List.of(MipsInstruction.of(MipsOpcode.LI, destination, new Imm(0)));
        }
        if (op == MipsOpcode.XORI && instruction.reg(0).equals(instruction.reg(1))
                || op == MipsOpcode.XOR && (instruction.reg(0).equals(instruction.reg(1))
                ^ instruction.reg(0).equals(instruction.reg(2)))) {
            return List.of();
        }
        if ((op == MipsOpcode.SLL || op == MipsOpcode.SRL || op == MipsOpcode.SRA)
                && instruction.reg(0).equals(instruction.reg(1))
                && instruction.imm(2).value() > 0) {
            if (op == MipsOpcode.SRA) {
                return List.of(MipsInstruction.of(MipsOpcode.SRA, destination, destination,
                        new Imm(31)));
            }
            return List.of(MipsInstruction.of(MipsOpcode.LI, destination, new Imm(0)));
        }
        if (op == MipsOpcode.ADDU && instruction.reg(0).equals(instruction.reg(1))
                && instruction.reg(0).equals(instruction.reg(2))) {
            return List.of(MipsInstruction.of(MipsOpcode.LI, destination, new Imm(0)));
        }
        if (op == MipsOpcode.ADDU && instruction.reg(0).equals(instruction.reg(1))
                && !instruction.reg(0).equals(instruction.reg(2))
                || op == MipsOpcode.ADDU && instruction.reg(0).equals(instruction.reg(2))
                && !instruction.reg(0).equals(instruction.reg(1))) {
            Reg addend = instruction.reg(1).equals(destination)
                    ? instruction.reg(2) : instruction.reg(1);
            return List.of(
                    MipsInstruction.of(MipsOpcode.SRL, remaining, remaining, new Imm(log)),
                    MipsInstruction.of(MipsOpcode.SLL, count, remaining, new Imm(log)),
                    MipsInstruction.of(MipsOpcode.MULT, addend, count),
                    MipsInstruction.of(MipsOpcode.MFLO, remaining),
                    MipsInstruction.of(MipsOpcode.ADDU, destination, destination, remaining));
        }
        if (op == MipsOpcode.SUBU && instruction.reg(0).equals(instruction.reg(1))
                && !instruction.reg(0).equals(instruction.reg(2))) {
            return List.of(
                    MipsInstruction.of(MipsOpcode.SRL, remaining, remaining, new Imm(log)),
                    MipsInstruction.of(MipsOpcode.SLL, count, remaining, new Imm(log)),
                    MipsInstruction.of(MipsOpcode.MULT, instruction.reg(2), count),
                    MipsInstruction.of(MipsOpcode.MFLO, remaining),
                    MipsInstruction.of(MipsOpcode.SUBU, destination, destination, remaining));
        }
        if (!instruction.readRegisters().contains(destination)
                && Set.of(MipsOpcode.ADDIU, MipsOpcode.ADDU, MipsOpcode.SUBU, MipsOpcode.XOR,
                        MipsOpcode.XORI, MipsOpcode.AND, MipsOpcode.ANDI, MipsOpcode.SLL,
                        MipsOpcode.SRL, MipsOpcode.SRA, MipsOpcode.SLT, MipsOpcode.SLTU,
                        MipsOpcode.LI, MipsOpcode.MOVE).contains(op)) {
            return List.of(instruction);
        }
        return List.of();
    }

    // controlOnly 时一组恰好执行 FACTOR 次且不再逐次判断，可把单指令递推折叠为一条。
    private List<MipsInstruction> collapse(MipsInstruction instruction, Reg temporary) {
        MipsOpcode op = instruction.opcode();
        Reg destination = instruction.writeRegisters().isEmpty()
                ? null : instruction.writeRegisters().get(0);
        if (destination == null) {
            return null;
        }
        if (op == MipsOpcode.ADDIU && instruction.reg(0).equals(instruction.reg(1))) {
            long delta = (long) instruction.imm(2).value() * FACTOR;
            if (delta < Short.MIN_VALUE || delta > Short.MAX_VALUE) {
                return null;
            }
            return delta == 0 ? List.of() : List.of(MipsInstruction.of(MipsOpcode.ADDIU,
                    destination, destination, new Imm((int) delta)));
        }
        if (op == MipsOpcode.XORI && instruction.reg(0).equals(instruction.reg(1))) {
            return (FACTOR & 1) == 0 ? List.of() : List.of(instruction);
        }
        if (op == MipsOpcode.XOR && instruction.reg(0).equals(instruction.reg(1))
                && instruction.reg(0).equals(instruction.reg(2))) {
            return List.of(instruction);
        }
        if (op == MipsOpcode.XOR && (instruction.reg(0).equals(instruction.reg(1))
                ^ instruction.reg(0).equals(instruction.reg(2)))) {
            return (FACTOR & 1) == 0 ? List.of() : List.of(instruction);
        }
        if ((op == MipsOpcode.SLL || op == MipsOpcode.SRL || op == MipsOpcode.SRA)
                && instruction.reg(0).equals(instruction.reg(1)) && instruction.imm(2).value() > 0) {
            long shift = (long) instruction.imm(2).value() * FACTOR;
            if (op == MipsOpcode.SLL && shift >= 32) {
                return List.of(MipsInstruction.of(MipsOpcode.LI, destination, new Imm(0)));
            }
            if (op == MipsOpcode.SRL && shift >= 32) {
                return List.of(MipsInstruction.of(MipsOpcode.LI, destination, new Imm(0)));
            }
            if (op == MipsOpcode.SRA && shift >= 32) {
                return List.of(MipsInstruction.of(MipsOpcode.SRA, destination, destination,
                        new Imm(31)));
            }
            return List.of(MipsInstruction.of(op, destination, destination, new Imm((int) shift)));
        }
        if (op == MipsOpcode.ADDU && instruction.reg(0).equals(instruction.reg(1))
                && instruction.reg(0).equals(instruction.reg(2))) {
            return List.of(MipsInstruction.of(MipsOpcode.SLL, destination, destination,
                    new Imm(Integer.numberOfTrailingZeros(FACTOR))));
        }
        if (op == MipsOpcode.ADDU && instruction.reg(0).equals(instruction.reg(1))
                && !instruction.reg(0).equals(instruction.reg(2))
                || op == MipsOpcode.ADDU && instruction.reg(0).equals(instruction.reg(2))
                && !instruction.reg(0).equals(instruction.reg(1))) {
            Reg addend = instruction.reg(1).equals(destination)
                    ? instruction.reg(2) : instruction.reg(1);
            return List.of(MipsInstruction.of(MipsOpcode.SLL, temporary, addend,
                            new Imm(Integer.numberOfTrailingZeros(FACTOR))),
                    MipsInstruction.of(MipsOpcode.ADDU, destination, destination, temporary));
        }
        if (op == MipsOpcode.SUBU && instruction.reg(0).equals(instruction.reg(1))
                && !instruction.reg(0).equals(instruction.reg(2))) {
            return List.of(MipsInstruction.of(MipsOpcode.SLL, temporary, instruction.reg(2),
                            new Imm(Integer.numberOfTrailingZeros(FACTOR))),
                    MipsInstruction.of(MipsOpcode.SUBU, destination, destination, temporary));
        }
        Set<Reg> reads = new HashSet<>(instruction.readRegisters());
        if (!reads.contains(destination)
                && Set.of(MipsOpcode.ADDIU, MipsOpcode.ADDU, MipsOpcode.SUBU, MipsOpcode.XOR,
                        MipsOpcode.XORI, MipsOpcode.AND, MipsOpcode.ANDI, MipsOpcode.SLL,
                        MipsOpcode.SRL, MipsOpcode.SRA, MipsOpcode.SLT, MipsOpcode.SLTU,
                        MipsOpcode.LI, MipsOpcode.MOVE).contains(op)) {
            return List.of(instruction);
        }
        return null;
    }

    private List<MipsInstruction> retarget(List<MipsInstruction> tail, int branchIndex,
                                           String target) {
        MipsInstruction branch = tail.get(branchIndex);
        tail.set(branchIndex, branch.withOperand(2, new LabelRef(target)));
        return tail;
    }

    private String unique(String candidate, Set<String> labels) {
        String result = candidate;
        int suffix = 0;
        while (labels.contains(result)) {
            result = candidate + suffix++;
        }
        return result;
    }

    private LiveSets liveSets(MipsFunction function, MipsCfg cfg) {
        int count = function.blocks().size();
        List<Set<Reg>> uses = new ArrayList<>();
        List<Set<Reg>> definitions = new ArrayList<>();
        for (MipsBasicBlock block : function.blocks()) {
            Set<Reg> use = new HashSet<>();
            Set<Reg> definition = new HashSet<>();
            for (MipsInstruction instruction : block.instructions()) {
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
        List<Set<Reg>> liveOut = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            liveIn.add(new HashSet<>());
            liveOut.add(new HashSet<>());
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int block = count - 1; block >= 0; block--) {
                Set<Reg> out = new HashSet<>();
                for (int successor : cfg.successors(block)) {
                    out.addAll(liveIn.get(successor));
                }
                Set<Reg> surviving = new HashSet<>(out);
                surviving.removeAll(definitions.get(block));
                Set<Reg> in = new HashSet<>(uses.get(block));
                in.addAll(surviving);
                if (!out.equals(liveOut.get(block)) || !in.equals(liveIn.get(block))) {
                    changed = true;
                    liveOut.set(block, out);
                    liveIn.set(block, in);
                }
            }
        }
        return new LiveSets(liveIn, liveOut);
    }

    private record LiveSets(List<Set<Reg>> liveIn, List<Set<Reg>> liveOut) {
    }

    private record Induction(Reg index, Reg bound, int step, int prefixEnd, int update) {
    }
}
