package opt.mips;

import backend.mips.mir.*;
import backend.mips.model.*;
import opt.OptConfig;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

// 把 MIR 中的虚拟值转换成物理寄存器。调用破坏集合来自 MIR，溢出槽和保存寄存器槽在着色后加入帧。
public final class MipsRegisterAllocator {
    private static final Reg[] CALLER_SAVED = {
            Reg.T0, Reg.T1, Reg.T2, Reg.T3, Reg.T4, Reg.T5, Reg.T6, Reg.T7,
            Reg.V0, Reg.V1, Reg.A0, Reg.A1, Reg.A2, Reg.A3
    };
    private static final Reg[] CALLEE_SAVED = {
            Reg.S0, Reg.S1, Reg.S2, Reg.S3, Reg.S4, Reg.S5, Reg.S6, Reg.S7
    };
    private static final Reg[] COLORS;
    private static final Reg SPILL_DATA = Reg.T8;
    private static final Reg SPILL_ADDRESS = Reg.T9;
    private static final int SPILL_RELOAD_COST = 2;

    static {
        COLORS = new Reg[CALLER_SAVED.length + CALLEE_SAVED.length];
        System.arraycopy(CALLER_SAVED, 0, COLORS, 0, CALLER_SAVED.length);
        System.arraycopy(CALLEE_SAVED, 0, COLORS, CALLER_SAVED.length, CALLEE_SAVED.length);
    }

    private static final class Variable {
        private final VirtualReg register;
        private final BitSet neighbors = new BitSet();
        private int forbiddenColors;
        private int hints;
        private int score;
        private int color = -1;

        private Variable(VirtualReg register) {
            this.register = register;
        }
    }

    private static final class Analysis {
        private final List<Variable> variables = new ArrayList<>();
        private final Map<VirtualReg, Integer> indices = new LinkedHashMap<>();
        private final Map<RegisterRef, Integer> liveIndices = new LinkedHashMap<>();
        private final List<RegisterRef> liveRegisters = new ArrayList<>();
        private final Map<VirtualReg, List<VirtualReg>> copies = new LinkedHashMap<>();
        private final List<BitSet> liveIn = new ArrayList<>();
        private final List<BitSet> liveOut = new ArrayList<>();
    }

    public MipsModule allocate(MirModule input, OptConfig config) {
        List<MipsFunction> functions = new ArrayList<>();
        for (MirFunction function : input.functions()) {
            functions.add(allocate(function));
        }
        List<MipsInstruction> prelude = new ArrayList<>();
        for (MirInstruction instruction : input.prelude()) {
            prelude.add(physical(instruction));
        }
        return new MipsModule(input.data(), prelude, functions);
    }

    private MipsFunction allocate(MirFunction function) {
        List<MirBasicBlock> working = parameterDefinitions(function);
        Analysis analysis = analyze(function, working);
        color(analysis);

        Map<VirtualReg, Reg> allocation = new LinkedHashMap<>();
        List<VirtualReg> spilled = new ArrayList<>();
        BitSet usedCalleeSaved = new BitSet(CALLEE_SAVED.length);
        for (Variable variable : analysis.variables) {
            if (variable.color < 0) {
                spilled.add(variable.register);
                continue;
            }
            Reg register = COLORS[variable.color];
            allocation.put(variable.register, register);
            if (variable.color >= CALLER_SAVED.length) {
                usedCalleeSaved.set(variable.color - CALLER_SAVED.length);
            }
        }

        FrameLayout layout = buildFrame(function, spilled, usedCalleeSaved);
        List<MipsBasicBlock> blocks = new ArrayList<>();
        for (MirBasicBlock block : function.blocks()) {
            List<MipsInstruction> lowered = new ArrayList<>();
            for (MirInstruction instruction : block.instructions()) {
                for (MirInstruction rewritten : rewriteSpills(instruction, allocation, layout.spillSlots)) {
                    MipsInstruction physical = physical(rewritten);
                    if (!isSelfMove(physical)) {
                        lowered.add(physical);
                    }
                }
            }
            blocks.add(new MipsBasicBlock(block.label(), lowered));
        }

        for (int i = 0; i < blocks.size(); i++) {
            List<MipsInstruction> rewritten = new ArrayList<>();
            for (MipsInstruction instruction : blocks.get(i).instructions()) {
                if (instruction.opcode() == MipsOpcode.JR && instruction.reg(0).equals(Reg.RA)) {
                    rewritten.addAll(epilogue(function, layout, usedCalleeSaved));
                }
                rewritten.add(instruction);
            }
            blocks.set(i, blocks.get(i).withInstructions(rewritten));
        }
        List<MipsBasicBlock> withEntry = new ArrayList<>();
        withEntry.add(new MipsBasicBlock(function.name(), prologue(
                function, layout, allocation, usedCalleeSaved)));
        withEntry.addAll(blocks);
        blocks = withEntry;
        FrameInfo frameInfo = new FrameInfo(layout.frameSize,
                -1, function.frame().savedRaOffset(),
                layout.spillNames, function.frame().allocaSlots());
        return new MipsFunction(function.name(), blocks, frameInfo);
    }

    private List<MirBasicBlock> parameterDefinitions(MirFunction function) {
        List<MirBasicBlock> blocks = new ArrayList<>(function.blocks());
        List<MirInstruction> entry = new ArrayList<>();
        for (int i = 0; i < function.parameters().size(); i++) {
            VirtualReg parameter = function.parameters().get(i);
            if (i < 4) {
                entry.add(MirInstruction.of(MipsOpcode.MOVE, parameter,
                        new Reg[]{Reg.A0, Reg.A1, Reg.A2, Reg.A3}[i]));
            } else {
                // 偏移在溢出布局完成后才确定；活跃性只关心这里定义参数虚拟值。
                entry.add(MirInstruction.of(MipsOpcode.LW, parameter, new MirMemRef(Reg.FP, 0)));
            }
        }
        entry.addAll(blocks.get(0).instructions());
        blocks.set(0, blocks.get(0).withInstructions(entry));
        return blocks;
    }

    private Analysis analyze(MirFunction function, List<MirBasicBlock> blocks) {
        Analysis analysis = new Analysis();
        MirFunction working = new MirFunction(function.name(), function.parameters(), blocks, function.frame());
        MirCfg cfg = new MirCfg(working);
        Map<MirInstruction, Integer> loopDepths = cfg.loopDepths();
        for (MirBasicBlock block : blocks) {
            for (MirInstruction instruction : block.instructions()) {
                for (RegisterRef register : instruction.reads()) {
                    liveIndex(analysis, register);
                    int weight = new int[]{1, 10, 100, 1000}[Math.min(3,
                            loopDepths.getOrDefault(instruction, 0))];
                    if (register instanceof VirtualReg virtual) {
                        variable(analysis, virtual).score += weight;
                    }
                }
                for (RegisterRef register : instruction.writes()) {
                    liveIndex(analysis, register);
                    if (register instanceof VirtualReg virtual) {
                        variable(analysis, virtual);
                    }
                }
                if (instruction.opcode() == MipsOpcode.MOVE) {
                    recordCopyHint(analysis, instruction.register(0), instruction.register(1));
                }
            }
        }
        int registerCount = analysis.liveIndices.size();
        List<BitSet> uses = new ArrayList<>();
        List<BitSet> definitions = new ArrayList<>();
        for (MirBasicBlock block : blocks) {
            BitSet use = new BitSet(registerCount);
            BitSet definition = new BitSet(registerCount);
            for (MirInstruction instruction : block.instructions()) {
                for (RegisterRef register : instruction.reads()) {
                    int index = analysis.liveIndices.get(register);
                    if (!definition.get(index)) {
                        use.set(index);
                    }
                }
                for (RegisterRef register : instruction.writes()) {
                    definition.set(analysis.liveIndices.get(register));
                }
            }
            uses.add(use);
            definitions.add(definition);
            analysis.liveIn.add(new BitSet(registerCount));
            analysis.liveOut.add(new BitSet(registerCount));
        }
        ArrayDeque<Integer> work = new ArrayDeque<>();
        boolean[] queued = new boolean[blocks.size()];
        for (int block = 0; block < blocks.size(); block++) {
            work.add(block);
            queued[block] = true;
        }
        while (!work.isEmpty()) {
            int block = work.remove();
            queued[block] = false;
            BitSet out = new BitSet(registerCount);
            for (int successor : cfg.successors().get(block)) {
                out.or(analysis.liveIn.get(successor));
            }
            analysis.liveOut.set(block, out);
            BitSet in = (BitSet) out.clone();
            in.andNot(definitions.get(block));
            in.or(uses.get(block));
            if (!in.equals(analysis.liveIn.get(block))) {
                analysis.liveIn.set(block, in);
                for (int predecessor : cfg.predecessors().get(block)) {
                    if (!queued[predecessor]) {
                        work.add(predecessor);
                        queued[predecessor] = true;
                    }
                }
            }
        }

        for (int block = blocks.size() - 1; block >= 0; block--) {
            BitSet live = (BitSet) analysis.liveOut.get(block).clone();
            List<MirInstruction> instructions = blocks.get(block).instructions();
            for (int i = instructions.size() - 1; i >= 0; i--) {
                MirInstruction instruction = instructions.get(i);
                List<RegisterRef> writes = instruction.writes();
                for (RegisterRef definition : writes) {
                    if (definition instanceof VirtualReg virtual) {
                        int variableIndex = analysis.indices.get(virtual);
                        Variable variable = analysis.variables.get(variableIndex);
                        for (int liveIndex = live.nextSetBit(0); liveIndex >= 0;
                             liveIndex = live.nextSetBit(liveIndex + 1)) {
                            RegisterRef other = analysis.liveRegisters.get(liveIndex);
                            if (other.equals(virtual)) {
                                continue;
                            }
                            if (other instanceof VirtualReg otherVirtual) {
                                int otherVariable = analysis.indices.get(otherVirtual);
                                variable.neighbors.set(otherVariable);
                                analysis.variables.get(otherVariable).neighbors.set(variableIndex);
                            } else if (other instanceof Reg physical) {
                                int color = colorIndex(physical);
                                if (color >= 0) {
                                    variable.forbiddenColors |= 1 << color;
                                }
                            }
                        }
                    } else if (definition instanceof Reg physical) {
                        int color = colorIndex(physical);
                        if (color >= 0) {
                            for (VirtualReg virtual : analysis.indices.keySet()) {
                                if (live.get(analysis.liveIndices.get(virtual))) {
                                    analysis.variables.get(analysis.indices.get(virtual))
                                            .forbiddenColors |= 1 << color;
                                }
                            }
                        }
                    }
                }
                for (RegisterRef definition : writes) {
                    live.clear(analysis.liveIndices.get(definition));
                }
                for (RegisterRef use : instruction.reads()) {
                    live.set(analysis.liveIndices.get(use));
                }
            }
        }
        return analysis;
    }

    private Variable variable(Analysis analysis, VirtualReg register) {
        Integer existing = analysis.indices.get(register);
        if (existing != null) {
            return analysis.variables.get(existing);
        }
        int index = analysis.variables.size();
        Variable variable = new Variable(register);
        analysis.variables.add(variable);
        analysis.indices.put(register, index);
        return variable;
    }

    private int liveIndex(Analysis analysis, RegisterRef register) {
        Integer existing = analysis.liveIndices.get(register);
        if (existing != null) {
            return existing;
        }
        int index = analysis.liveRegisters.size();
        analysis.liveRegisters.add(register);
        analysis.liveIndices.put(register, index);
        return index;
    }

    private void recordCopyHint(Analysis analysis, RegisterRef destination, RegisterRef source) {
        if (destination instanceof VirtualReg virtualDestination && source instanceof Reg physicalSource) {
            int color = colorIndex(physicalSource);
            if (color >= 0) {
                variable(analysis, virtualDestination).hints |= 1 << color;
            }
        } else if (destination instanceof Reg physicalDestination && source instanceof VirtualReg virtualSource) {
            int color = colorIndex(physicalDestination);
            if (color >= 0) {
                variable(analysis, virtualSource).hints |= 1 << color;
            }
        } else if (destination instanceof VirtualReg virtualDestination
                && source instanceof VirtualReg virtualSource) {
            analysis.copies.computeIfAbsent(virtualDestination, ignored -> new ArrayList<>())
                    .add(virtualSource);
            analysis.copies.computeIfAbsent(virtualSource, ignored -> new ArrayList<>())
                    .add(virtualDestination);
        }
    }

    private void color(Analysis analysis) {
        int count = analysis.variables.size();
        int[] neighborColors = new int[count];
        long[] pressure = new long[count];
        for (int i = 0; i < count; i++) {
            for (int neighbor = analysis.variables.get(i).neighbors.nextSetBit(0); neighbor >= 0;
                 neighbor = analysis.variables.get(i).neighbors.nextSetBit(neighbor + 1)) {
                pressure[i] += analysis.variables.get(neighbor).score;
            }
        }
        int allColors = (1 << COLORS.length) - 1;
        int colored = 0;
        while (colored < count) {
            int selected = -1;
            int bestSaturation = -1;
            long bestPressure = -1;
            int bestScore = -1;
            for (int i = 0; i < count; i++) {
                Variable variable = analysis.variables.get(i);
                if (variable.color != -1) {
                    continue;
                }
                int saturation = Integer.bitCount(neighborColors[i]
                        & ~variable.forbiddenColors & allColors);
                if (selected < 0 || saturation > bestSaturation
                        || saturation == bestSaturation && pressure[i] > bestPressure
                        || saturation == bestSaturation && pressure[i] == bestPressure
                        && variable.score > bestScore) {
                    selected = i;
                    bestSaturation = saturation;
                    bestPressure = pressure[i];
                    bestScore = variable.score;
                }
            }
            Variable variable = analysis.variables.get(selected);
            int available = allColors & ~variable.forbiddenColors & ~neighborColors[selected];
            int preferred = variable.hints;
            for (VirtualReg partner : analysis.copies.getOrDefault(variable.register, List.of())) {
                int partnerColor = analysis.variables.get(analysis.indices.get(partner)).color;
                if (partnerColor >= 0) {
                    preferred |= 1 << partnerColor;
                }
            }
            int selectedColor = firstColor(available & preferred);
            if (selectedColor < 0) {
                selectedColor = firstColor(available);
            }
            variable.color = selectedColor < 0 ? -2 : selectedColor;
            colored++;
            if (selectedColor >= 0) {
                for (int neighbor = variable.neighbors.nextSetBit(0); neighbor >= 0;
                     neighbor = variable.neighbors.nextSetBit(neighbor + 1)) {
                    neighborColors[neighbor] |= 1 << selectedColor;
                }
            }
        }
    }

    private int firstColor(int mask) {
        return mask == 0 ? -1 : Integer.numberOfTrailingZeros(mask);
    }

    private int colorIndex(Reg register) {
        for (int i = 0; i < COLORS.length; i++) {
            if (COLORS[i].equals(register)) {
                return i;
            }
        }
        return -1;
    }

    private static final class FrameLayout {
        private int frameSize;
        private final Map<VirtualReg, StackSlot> spillSlots = new LinkedHashMap<>();
        private final Map<Reg, StackSlot> savedSlots = new LinkedHashMap<>();
        private final Map<String, StackSlot> spillNames = new LinkedHashMap<>();
    }

    private FrameLayout buildFrame(MirFunction function, List<VirtualReg> spilled,
                                   BitSet usedCalleeSaved) {
        FrameLayout result = new FrameLayout();
        int cursor = function.frame().baseFrameSize();
        for (VirtualReg virtual : spilled) {
            cursor = align(cursor, 4);
            StackSlot slot = new StackSlot(cursor);
            result.spillSlots.put(virtual, slot);
            result.spillNames.put(virtual.name(), slot);
            cursor += 4;
        }
        if (!function.name().equals("main")) {
            for (int i = 0; i < CALLEE_SAVED.length; i++) {
                if (usedCalleeSaved.get(i)) {
                    cursor = align(cursor, 4);
                    result.savedSlots.put(CALLEE_SAVED[i], new StackSlot(cursor));
                    cursor += 4;
                }
            }
        }
        result.frameSize = align(cursor, 8);
        return result;
    }

    private List<MirInstruction> rewriteSpills(
            MirInstruction instruction, Map<VirtualReg, Reg> allocation,
            Map<VirtualReg, StackSlot> spillSlots) {
        LinkedHashSet<VirtualReg> spilledReads = new LinkedHashSet<>();
        for (RegisterRef read : instruction.reads()) {
            if (read instanceof VirtualReg virtual && spillSlots.containsKey(virtual)) {
                spilledReads.add(virtual);
            }
        }
        if (spilledReads.size() > 2) {
            throw new IllegalStateException("单条 MIR 指令最多需要两个溢出重载寄存器: " + instruction);
        }
        Map<VirtualReg, Reg> reload = new LinkedHashMap<>();
        int nextScratch = 0;
        for (VirtualReg virtual : spilledReads) {
            reload.put(virtual, nextScratch++ == 0 ? SPILL_DATA : SPILL_ADDRESS);
        }
        VirtualReg spilledDefinition = null;
        for (RegisterRef write : instruction.writes()) {
            if (write instanceof VirtualReg virtual && spillSlots.containsKey(virtual)) {
                spilledDefinition = virtual;
                break;
            }
        }
        Reg definitionRegister = spilledDefinition == null ? null
                : spilledReads.isEmpty() ? SPILL_DATA : reload.get(spilledReads.iterator().next());
        VirtualReg spilledDefinitionValue = spilledDefinition;

        List<MirInstruction> result = new ArrayList<>();
        for (Map.Entry<VirtualReg, Reg> entry : reload.entrySet()) {
            loadSpill(result, entry.getValue(), spillSlots.get(entry.getKey()));
        }
        MirInstruction replaced = instruction.replaceRegisters(register -> {
            if (register instanceof Reg physical) {
                // MIR 用 fp 表示固定帧基址；分配后的栈帧由 sp 直接定位。
                return physical.equals(Reg.FP) ? Reg.SP : physical;
            }
            VirtualReg virtual = (VirtualReg) register;
            if (reload.containsKey(virtual)) {
                return reload.get(virtual);
            }
            if (virtual.equals(spilledDefinitionValue)) {
                return definitionRegister;
            }
            Reg allocated = allocation.get(virtual);
            if (allocated == null) {
                throw new IllegalStateException("虚拟寄存器未分配也未溢出: " + virtual);
            }
            return allocated;
        });
        if (!(replaced.opcode() == MipsOpcode.MOVE && replaced.register(0).equals(replaced.register(1)))) {
            result.add(replaced);
        }
        if (spilledDefinition != null) {
            storeSpill(result, definitionRegister, spillSlots.get(spilledDefinition));
        }
        return result;
    }

    private void loadSpill(List<MirInstruction> output, Reg target, StackSlot slot) {
        if (fitsImmediate(slot.offset())) {
            output.add(MirInstruction.of(MipsOpcode.LW, target,
                    new MirMemRef(Reg.SP, slot.offset())));
        } else {
            output.add(MirInstruction.of(MipsOpcode.LI, target, new MirImmediate(slot.offset())));
            output.add(MirInstruction.of(MipsOpcode.ADDU, target, Reg.SP, target));
            output.add(MirInstruction.of(MipsOpcode.LW, target, new MirMemRef(target, 0)));
        }
    }

    private void storeSpill(List<MirInstruction> output, Reg source, StackSlot slot) {
        if (fitsImmediate(slot.offset())) {
            output.add(MirInstruction.of(MipsOpcode.SW, source,
                    new MirMemRef(Reg.SP, slot.offset())));
        } else {
            output.add(MirInstruction.of(MipsOpcode.LI, SPILL_ADDRESS,
                    new MirImmediate(slot.offset())));
            output.add(MirInstruction.of(MipsOpcode.ADDU, SPILL_ADDRESS, Reg.SP, SPILL_ADDRESS));
            output.add(MirInstruction.of(MipsOpcode.SW, source, new MirMemRef(SPILL_ADDRESS, 0)));
        }
    }

    private List<MipsInstruction> prologue(MirFunction function, FrameLayout layout,
                                           Map<VirtualReg, Reg> allocation, BitSet usedCalleeSaved) {
        List<MipsInstruction> result = new ArrayList<>();
        if (layout.frameSize > 0) {
            appendAddImmediate(result, Reg.SP, Reg.SP, -layout.frameSize);
        }
        if (function.frame().savedRaOffset() >= 0) {
            appendStore(result, Reg.RA, function.frame().savedRaOffset(), Reg.SP);
        }
        if (!function.name().equals("main")) {
            for (int i = 0; i < CALLEE_SAVED.length; i++) {
                if (usedCalleeSaved.get(i)) {
                    appendStore(result, CALLEE_SAVED[i], layout.savedSlots.get(CALLEE_SAVED[i]).offset(), Reg.SP);
                }
            }
        }
        Reg[] arguments = {Reg.A0, Reg.A1, Reg.A2, Reg.A3};
        for (int i = 0; i < function.parameters().size(); i++) {
            VirtualReg parameter = function.parameters().get(i);
            Reg allocated = allocation.get(parameter);
            StackSlot spill = layout.spillSlots.get(parameter);
            if (i < arguments.length) {
                Reg target = allocated != null ? allocated : SPILL_DATA;
                if (!target.equals(arguments[i])) {
                    result.add(MipsInstruction.of(MipsOpcode.MOVE, target, arguments[i]));
                }
                if (spill != null) {
                    appendStore(result, target, spill.offset(), Reg.SP);
                }
            } else {
                Reg target = allocated != null ? allocated : SPILL_DATA;
                appendLoadFromFrame(result, target, layout.frameSize + (i - 4) * 4);
                if (spill != null) {
                    appendStore(result, target, spill.offset(), Reg.SP);
                }
            }
        }
        return result;
    }

    private List<MipsInstruction> epilogue(MirFunction function, FrameLayout layout,
                                           BitSet usedCalleeSaved) {
        List<MipsInstruction> result = new ArrayList<>();
        if (!function.name().equals("main")) {
            for (int i = 0; i < CALLEE_SAVED.length; i++) {
                if (usedCalleeSaved.get(i)) {
                    appendLoadFromFrame(result, CALLEE_SAVED[i],
                            layout.savedSlots.get(CALLEE_SAVED[i]).offset());
                }
            }
        }
        if (function.frame().savedRaOffset() >= 0) {
            appendLoadFromFrame(result, Reg.RA, function.frame().savedRaOffset());
        }
        if (layout.frameSize > 0) {
            appendAddImmediate(result, Reg.SP, Reg.SP, layout.frameSize);
        }
        return result;
    }

    private void appendLoadFromFrame(List<MipsInstruction> output, Reg target, int offset) {
        if (fitsImmediate(offset)) {
            output.add(MipsInstruction.of(MipsOpcode.LW, target, new MemRef(Reg.SP, offset)));
        } else {
            output.add(MipsInstruction.of(MipsOpcode.LI, target, new Imm(offset)));
            output.add(MipsInstruction.of(MipsOpcode.ADDU, target, Reg.SP, target));
            output.add(MipsInstruction.of(MipsOpcode.LW, target, new MemRef(target, 0)));
        }
    }

    private void appendStore(List<MipsInstruction> output, Reg source, int offset, Reg base) {
        if (fitsImmediate(offset)) {
            output.add(MipsInstruction.of(MipsOpcode.SW, source, new MemRef(base, offset)));
        } else {
            output.add(MipsInstruction.of(MipsOpcode.LI, SPILL_ADDRESS, new Imm(offset)));
            output.add(MipsInstruction.of(MipsOpcode.ADDU, SPILL_ADDRESS, base, SPILL_ADDRESS));
            output.add(MipsInstruction.of(MipsOpcode.SW, source, new MemRef(SPILL_ADDRESS, 0)));
        }
    }

    private void appendAddImmediate(List<MipsInstruction> output, Reg destination, Reg base, int value) {
        if (fitsImmediate(value)) {
            output.add(MipsInstruction.of(MipsOpcode.ADDIU, destination, base, new Imm(value)));
        } else {
            output.add(MipsInstruction.of(MipsOpcode.LI, SPILL_ADDRESS, new Imm(value)));
            output.add(MipsInstruction.of(MipsOpcode.ADDU, destination, base, SPILL_ADDRESS));
        }
    }

    private MipsInstruction physical(MirInstruction instruction) {
        List<MipsOperand> operands = new ArrayList<>();
        for (MirOperand operand : instruction.operands()) {
            if (operand instanceof Reg register) {
                operands.add(register);
            } else if (operand instanceof VirtualReg virtual) {
                throw new IllegalStateException("最终机器指令仍含虚拟寄存器: " + virtual);
            } else if (operand instanceof MirMemRef memory) {
                if (!(memory.base() instanceof Reg base)) {
                    throw new IllegalStateException("最终访存基址不是物理寄存器: " + memory.base());
                }
                operands.add(new MemRef(base, memory.offset()));
            } else if (operand instanceof MirImmediate immediate) {
                operands.add(new Imm(immediate.value()));
            } else if (operand instanceof MirLabel label) {
                operands.add(new LabelRef(label.name()));
            } else {
                throw new IllegalStateException("未知 MIR 操作数: " + operand);
            }
        }
        return new MipsInstruction(instruction.opcode(), operands);
    }

    private boolean isSelfMove(MipsInstruction instruction) {
        return instruction.opcode() == MipsOpcode.MOVE && instruction.reg(0).equals(instruction.reg(1));
    }

    private boolean fitsImmediate(int value) {
        return value >= Short.MIN_VALUE && value <= Short.MAX_VALUE;
    }

    private int align(int value, int alignment) {
        return (value + alignment - 1) / alignment * alignment;
    }
}
