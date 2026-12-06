package backend.mips;

import backend.mips.model.*;
import ir.model.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 朴素的 LLVM IR 到 MIPS 后端：虚拟寄存器全部栈化，直接生成类型化机器模块。
public final class MipsGenerator {
    private static final class Frame {
        private final Map<IrRegister, Integer> registerOffsets = new HashMap<>();
        private final Map<IrAlloca, Integer> allocaOffsets = new HashMap<>();
        private int frameSize;
        private int savedFpOffset;
        private int savedRaOffset;
    }

    private IrFunction function;
    private Frame frame;
    private List<MipsInstruction> instructions;
    private final Map<IrRegister, IrCompare> fusedBranchComparisons = new HashMap<>();

    public MipsModule generate(IrModule module) {
        List<MipsData> data = new ArrayList<>();
        for (IrGlobalVariable global : module.globals()) {
            lowerGlobal(global, data);
        }
        List<MipsInstruction> prelude = new ArrayList<>();
        prelude.add(MipsInstruction.of(MipsOpcode.J, new LabelRef("main")));
        List<MipsFunction> functions = new ArrayList<>();
        for (IrFunction irFunction : module.functions()) {
            functions.add(lowerFunction(irFunction));
        }
        return new MipsModule(data, prelude, functions);
    }

    private void lowerGlobal(IrGlobalVariable global, List<MipsData> data) {
        if (alignmentOf(global.valueType()) == 4) {
            data.add(MipsData.align(2));
        }
        data.add(MipsData.label(global.name()));
        int size = sizeOf(global.valueType());
        if (global.isZeroInitialized()) {
            data.add(MipsData.space(size));
            return;
        }
        List<Integer> values = global.initializer().stream().map(IrConstant::value).toList();
        boolean word = global.valueType().isArray()
                ? global.valueType().elementType() == IrType.I32
                : global.initializer().get(0).type() == IrType.I32;
        data.add(word ? MipsData.words(values) : MipsData.bytes(values));
    }

    private MipsFunction lowerFunction(IrFunction irFunction) {
        function = lowerPhis(irFunction);
        selectFusedBranchComparisons();
        frame = buildFrame(function);

        instructions = new ArrayList<>();
        if (frame.frameSize > 0) {
            appendAddImmediate("$sp", "$sp", -frame.frameSize);
        }
        if (frame.savedRaOffset >= 0) {
            appendStore("$ra", frame.savedRaOffset, "$sp");
        }
        if (frame.savedFpOffset >= 0) {
            appendStore("$fp", frame.savedFpOffset, "$sp");
        }
        emit(MipsOpcode.MOVE, MipsInstruction.FrameRole.PROLOGUE, Reg.FP, Reg.SP);

        List<IrRegister> parameters = function.parameters();
        Reg[] argumentRegisters = {Reg.A0, Reg.A1, Reg.A2, Reg.A3};
        for (int i = 0; i < parameters.size(); i++) {
            int target = frame.registerOffsets.get(parameters.get(i));
            if (i < 4) {
                appendStore(argumentRegisters[i].name(), target, "$fp");
            } else {
                int source = frame.frameSize + (i - 4) * 4;
                appendLoad("$t0", source, "$fp");
                appendStore("$t0", target, "$fp");
            }
        }

        List<MipsBasicBlock> blocks = new ArrayList<>();
        blocks.add(new MipsBasicBlock(function.name(), instructions));
        for (IrBasicBlock block : layoutBlocks(function)) {
            instructions = new ArrayList<>();
            for (IrInstruction instruction : block.instructions()) {
                lowerInstruction(instruction);
            }
            blocks.add(new MipsBasicBlock(blockLabel(block.label()), instructions));
        }
        MipsFunction result = new MipsFunction(function.name(), blocks, frameInfo(frame));
        fusedBranchComparisons.clear();
        function = null;
        frame = null;
        instructions = null;
        return result;
    }

    private FrameInfo frameInfo(Frame frame) {
        Map<String, StackSlot> registers = new HashMap<>();
        frame.registerOffsets.forEach((register, offset) ->
                registers.put(register.name(), new StackSlot(offset)));
        Map<String, StackSlot> allocas = new HashMap<>();
        frame.allocaOffsets.forEach((alloca, offset) ->
                allocas.put(alloca.result().name(), new StackSlot(offset)));
        return new FrameInfo(frame.frameSize, frame.savedFpOffset, frame.savedRaOffset,
                registers, allocas);
    }

    private void selectFusedBranchComparisons() {
        fusedBranchComparisons.clear();
        Map<IrRegister, Integer> useCounts = new HashMap<>();
        for (IrBasicBlock block : function.basicBlocks()) {
            for (IrInstruction instruction : block.instructions()) {
                for (IrValue input : instruction.inputs()) {
                    if (input instanceof IrRegister register) {
                        useCounts.merge(register, 1, Integer::sum);
                    }
                }
            }
        }
        for (IrBasicBlock block : function.basicBlocks()) {
            Map<IrRegister, IrCompare> local = new HashMap<>();
            for (IrInstruction instruction : block.instructions()) {
                if (instruction instanceof IrCompare compare) {
                    local.put(compare.result(), compare);
                } else if (instruction instanceof IrBranch branch
                        && branch.condition() instanceof IrRegister condition) {
                    IrCompare compare = local.get(condition);
                    if (compare != null && useCounts.getOrDefault(condition, 0) == 1) {
                        fusedBranchComparisons.put(condition, compare);
                    }
                }
            }
        }
    }

    private List<IrBasicBlock> layoutBlocks(IrFunction function) {
        Map<String, IrBasicBlock> byLabel = new HashMap<>();
        for (IrBasicBlock block : function.basicBlocks()) {
            byLabel.put(block.label(), block);
        }
        List<IrBasicBlock> result = new ArrayList<>();
        Set<String> placed = new HashSet<>();
        IrBasicBlock current = function.basicBlocks().get(0);
        while (current != null) {
            result.add(current);
            placed.add(current.label());
            String preferred = null;
            if (!current.instructions().isEmpty()) {
                IrInstruction last = current.instructions().get(current.instructions().size() - 1);
                if (last instanceof IrJump jump) {
                    preferred = jump.targetLabel();
                } else if (last instanceof IrBranch branch) {
                    preferred = branch.falseLabel();
                }
            }
            current = preferred == null || placed.contains(preferred) ? null : byLabel.get(preferred);
            if (current == null) {
                for (IrBasicBlock candidate : function.basicBlocks()) {
                    if (!placed.contains(candidate.label())) {
                        current = candidate;
                        break;
                    }
                }
            }
        }
        return result;
    }

    private record PendingCopy(IrRegister destination, IrValue source) {
    }

    private IrFunction lowerPhis(IrFunction source) {
        Map<String, List<PendingCopy>> insertions = new LinkedHashMap<>();
        for (IrBasicBlock block : source.basicBlocks()) {
            for (IrInstruction instruction : block.instructions()) {
                if (instruction instanceof IrPhi phi) {
                    for (IrPhiOperand operand : phi.operands()) {
                        insertions.computeIfAbsent(operand.label(), key -> new ArrayList<>())
                                .add(new PendingCopy(phi.result(), operand.value()));
                    }
                }
            }
        }
        IrFunction result = new IrFunction(source.name(), source.returnType(), source.parameters());
        for (IrBasicBlock block : source.basicBlocks()) {
            List<IrInstruction> instructions = new ArrayList<>();
            for (IrInstruction instruction : block.instructions()) {
                if (!(instruction instanceof IrPhi)) {
                    instructions.add(instruction);
                }
            }
            List<PendingCopy> copies = insertions.get(block.label());
            if (copies != null) {
                int index = instructions.isEmpty() ? 0 : instructions.size() - 1;
                instructions.addAll(index, lowerParallelCopies(copies, block.label()));
            }
            IrBasicBlock copy = new IrBasicBlock(block.label());
            for (IrInstruction instruction : instructions) {
                copy.addInstruction(instruction);
            }
            result.addBasicBlock(copy);
        }
        return result;
    }

    private List<IrInstruction> lowerParallelCopies(List<PendingCopy> copies, String blockLabel) {
        Map<IrRegister, IrValue> pending = new LinkedHashMap<>();
        for (PendingCopy copy : copies) {
            if (!copy.destination().equals(copy.source())) {
                pending.put(copy.destination(), copy.source());
            }
        }
        List<IrInstruction> result = new ArrayList<>();
        while (!pending.isEmpty()) {
            Set<IrValue> sources = new HashSet<>(pending.values());
            IrRegister ready = null;
            for (IrRegister destination : pending.keySet()) {
                if (!sources.contains(destination)) {
                    ready = destination;
                    break;
                }
            }
            if (ready != null) {
                result.add(new IrMove(ready, pending.remove(ready)));
                continue;
            }
            IrRegister destination = pending.keySet().iterator().next();
            IrRegister saved = new IrRegister(destination.name() + "_save_" + blockLabel,
                    destination.type());
            result.add(new IrMove(saved, destination));
            pending.replaceAll((key, source) -> source.equals(destination) ? saved : source);
        }
        return result;
    }

    private void lowerInstruction(IrInstruction instruction) {
        if (instruction instanceof IrAlloca alloca) {
            int offset = frame.allocaOffsets.get(alloca);
            appendAddImmediate("$t0", "$fp", offset);
            storeRegister(alloca.result(), "$t0");
        } else if (instruction instanceof IrLoad load) {
            loadOperand(load.pointer(), Reg.T0);
            emit(isWord(load.result().type()) ? MipsOpcode.LW : MipsOpcode.LBU,
                    Reg.T1, new MemRef(Reg.T0, 0));
            storeRegister(load.result(), Reg.T1);
        } else if (instruction instanceof IrStore store) {
            loadOperand(store.value(), Reg.T0);
            loadOperand(store.pointer(), Reg.T1);
            emit(isWord(store.value().type()) ? MipsOpcode.SW : MipsOpcode.SB,
                    Reg.T0, new MemRef(Reg.T1, 0));
        } else if (instruction instanceof IrBinary binary) {
            lowerBinary(binary);
        } else if (instruction instanceof IrCompare compare) {
            if (!fusedBranchComparisons.containsKey(compare.result())) {
                lowerCompare(compare);
            }
        } else if (instruction instanceof IrCast cast) {
            lowerCast(cast);
        } else if (instruction instanceof IrGep gep) {
            lowerGep(gep);
        } else if (instruction instanceof IrCall call) {
            lowerCall(call);
        } else if (instruction instanceof IrMove move) {
            loadOperand(move.value(), Reg.T0);
            storeRegister(move.result(), Reg.T0);
        } else if (instruction instanceof IrBranch branch) {
            IrCompare compare = fusedBranchComparisons.get(branch.condition());
            if (compare != null) {
                lowerCompareBranch(compare, branch.trueLabel(), branch.falseLabel());
            } else {
                loadOperand(branch.condition(), Reg.T0);
                emit(MipsOpcode.BNE, Reg.T0, Reg.ZERO, blockRef(branch.trueLabel()));
                emit(MipsOpcode.J, blockRef(branch.falseLabel()));
            }
        } else if (instruction instanceof IrJump jump) {
            emit(MipsOpcode.J, blockRef(jump.targetLabel()));
        } else if (instruction instanceof IrReturn ret) {
            lowerReturn(ret);
        } else {
            throw new UnsupportedOperationException(
                    "未知 MIPS 输入指令 " + instruction.getClass().getSimpleName());
        }
    }

    private void lowerCompareBranch(IrCompare compare, String trueLabel, String falseLabel) {
        IrValue left = compare.left();
        IrValue right = compare.right();
        String predicate = compare.predicate();
        if ((predicate.equals("eq") || predicate.equals("ne"))
                && left instanceof IrConstant constant && constant.value() == 0) {
            left = right;
            right = constant;
        }
        loadOperand(left, Reg.T0);
        if (predicate.equals("eq") || predicate.equals("ne")) {
            Reg rightRegister = Reg.T1;
            if (right instanceof IrConstant constant && constant.value() == 0) {
                rightRegister = Reg.ZERO;
            } else {
                loadOperand(right, Reg.T1);
            }
            emit(predicate.equals("eq") ? MipsOpcode.BEQ : MipsOpcode.BNE,
                    Reg.T0, rightRegister, blockRef(trueLabel));
        } else {
            loadOperand(right, Reg.T1);
            boolean unsigned = left.type() == IrType.I8;
            switch (predicate) {
                case "slt", "ult" -> {
                    emit(unsigned ? MipsOpcode.SLTU : MipsOpcode.SLT, Reg.T2, Reg.T0, Reg.T1);
                    emit(MipsOpcode.BNE, Reg.T2, Reg.ZERO, blockRef(trueLabel));
                }
                case "sgt", "ugt" -> {
                    emit(unsigned ? MipsOpcode.SLTU : MipsOpcode.SLT, Reg.T2, Reg.T1, Reg.T0);
                    emit(MipsOpcode.BNE, Reg.T2, Reg.ZERO, blockRef(trueLabel));
                }
                case "sle", "ule" -> {
                    emit(unsigned ? MipsOpcode.SLTU : MipsOpcode.SLT, Reg.T2, Reg.T1, Reg.T0);
                    emit(MipsOpcode.BEQ, Reg.T2, Reg.ZERO, blockRef(trueLabel));
                }
                case "sge", "uge" -> {
                    emit(unsigned ? MipsOpcode.SLTU : MipsOpcode.SLT, Reg.T2, Reg.T0, Reg.T1);
                    emit(MipsOpcode.BEQ, Reg.T2, Reg.ZERO, blockRef(trueLabel));
                }
                default -> throw new UnsupportedOperationException("未知比较 " + predicate);
            }
        }
        emit(MipsOpcode.J, blockRef(falseLabel));
    }

    private void lowerBinary(IrBinary binary) {
        IrValue left = binary.left();
        IrValue right = binary.right();
        if (left instanceof IrConstant && !(right instanceof IrConstant)
                && (binary.opcode().equals("add") || binary.opcode().equals("mul")
                || binary.opcode().equals("and"))) {
            left = right;
            right = binary.left();
        }
        loadOperand(left, Reg.T0);
        if (right instanceof IrConstant constant) {
            long negated = -(long) constant.value();
            switch (binary.opcode()) {
                case "add" -> {
                    if (fitsImmediate(constant.value())) {
                        emit(MipsOpcode.ADDIU, Reg.T2, Reg.T0, new Imm(constant.value()));
                    } else {
                        loadOperand(right, Reg.T1);
                        lowerRegularBinary(binary.opcode());
                    }
                }
                case "sub" -> {
                    if (negated >= Short.MIN_VALUE && negated <= Short.MAX_VALUE) {
                        emit(MipsOpcode.ADDIU, Reg.T2, Reg.T0, new Imm((int) negated));
                    } else {
                        loadOperand(right, Reg.T1);
                        lowerRegularBinary(binary.opcode());
                    }
                }
                case "shl" -> emit(MipsOpcode.SLL, Reg.T2, Reg.T0, new Imm(constant.value()));
                case "lshr" -> emit(MipsOpcode.SRL, Reg.T2, Reg.T0, new Imm(constant.value()));
                case "ashr" -> emit(MipsOpcode.SRA, Reg.T2, Reg.T0, new Imm(constant.value()));
                case "and" -> {
                    if (constant.value() >= 0 && constant.value() <= 0xffff) {
                        emit(MipsOpcode.ANDI, Reg.T2, Reg.T0, new Imm(constant.value()));
                    } else {
                        loadOperand(right, Reg.T1);
                        lowerRegularBinary(binary.opcode());
                    }
                }
                default -> {
                    loadOperand(right, Reg.T1);
                    lowerRegularBinary(binary.opcode());
                }
            }
        } else {
            loadOperand(right, Reg.T1);
            lowerRegularBinary(binary.opcode());
        }
        if (binary.result().type() == IrType.I8) {
            emit(MipsOpcode.ANDI, Reg.T2, Reg.T2, new Imm(0xff));
        }
        storeRegister(binary.result(), Reg.T2);
    }

    private void lowerRegularBinary(String opcode) {
        switch (opcode) {
            case "add" -> emit(MipsOpcode.ADDU, Reg.T2, Reg.T0, Reg.T1);
            case "sub" -> emit(MipsOpcode.SUBU, Reg.T2, Reg.T0, Reg.T1);
            case "mul" -> {
                emit(MipsOpcode.MULT, Reg.T0, Reg.T1);
                emit(MipsOpcode.MFLO, Reg.T2);
            }
            case "mulhu" -> {
                emit(MipsOpcode.MULTU, Reg.T0, Reg.T1);
                emit(MipsOpcode.MFHI, Reg.T2);
            }
            case "sdiv" -> {
                emit(MipsOpcode.DIV, Reg.T0, Reg.T1);
                emit(MipsOpcode.MFLO, Reg.T2);
            }
            case "srem" -> {
                emit(MipsOpcode.DIV, Reg.T0, Reg.T1);
                emit(MipsOpcode.MFHI, Reg.T2);
            }
            case "udiv" -> {
                emit(MipsOpcode.DIVU, Reg.T0, Reg.T1);
                emit(MipsOpcode.MFLO, Reg.T2);
            }
            case "urem" -> {
                emit(MipsOpcode.DIVU, Reg.T0, Reg.T1);
                emit(MipsOpcode.MFHI, Reg.T2);
            }
            case "and" -> emit(MipsOpcode.AND, Reg.T2, Reg.T0, Reg.T1);
            case "xor" -> emit(MipsOpcode.XOR, Reg.T2, Reg.T0, Reg.T1);
            default -> throw new UnsupportedOperationException("未知二元运算 " + opcode);
        }
    }

    private void lowerCompare(IrCompare compare) {
        IrValue left = compare.left();
        IrValue right = compare.right();
        String predicate = compare.predicate();
        if ((predicate.equals("eq") || predicate.equals("ne"))
                && left instanceof IrConstant constant && constant.value() == 0) {
            left = right;
            right = constant;
        }
        loadOperand(left, Reg.T0);
        boolean zeroCompare = (predicate.equals("eq") || predicate.equals("ne"))
                && right instanceof IrConstant constant && constant.value() == 0;
        if (!zeroCompare) {
            loadOperand(right, Reg.T1);
        }
        boolean unsigned = left.type() == IrType.I8;
        switch (predicate) {
            case "eq" -> {
                if (zeroCompare) {
                    emit(MipsOpcode.SLTIU, Reg.T2, Reg.T0, new Imm(1));
                } else {
                    emit(MipsOpcode.XOR, Reg.T2, Reg.T0, Reg.T1);
                    emit(MipsOpcode.SLTIU, Reg.T2, Reg.T2, new Imm(1));
                }
            }
            case "ne" -> {
                if (zeroCompare) {
                    emit(MipsOpcode.SLTU, Reg.T2, Reg.ZERO, Reg.T0);
                } else {
                    emit(MipsOpcode.XOR, Reg.T2, Reg.T0, Reg.T1);
                    emit(MipsOpcode.SLTU, Reg.T2, Reg.ZERO, Reg.T2);
                }
            }
            case "slt", "ult" -> emit(unsigned ? MipsOpcode.SLTU : MipsOpcode.SLT,
                    Reg.T2, Reg.T0, Reg.T1);
            case "sgt", "ugt" -> emit(unsigned ? MipsOpcode.SLTU : MipsOpcode.SLT,
                    Reg.T2, Reg.T1, Reg.T0);
            case "sle", "ule" -> {
                emit(unsigned ? MipsOpcode.SLTU : MipsOpcode.SLT, Reg.T2, Reg.T1, Reg.T0);
                emit(MipsOpcode.XORI, Reg.T2, Reg.T2, new Imm(1));
            }
            case "sge", "uge" -> {
                emit(unsigned ? MipsOpcode.SLTU : MipsOpcode.SLT, Reg.T2, Reg.T0, Reg.T1);
                emit(MipsOpcode.XORI, Reg.T2, Reg.T2, new Imm(1));
            }
            default -> throw new UnsupportedOperationException("未知比较 " + predicate);
        }
        storeRegister(compare.result(), Reg.T2);
    }

    private void lowerCast(IrCast cast) {
        loadOperand(cast.value(), Reg.T0);
        if (cast.targetType() == IrType.I8) {
            emit(MipsOpcode.ANDI, Reg.T2, Reg.T0, new Imm(0xff));
        } else if (cast.targetType() == IrType.I1 && cast.opcode().equals("trunc")) {
            emit(MipsOpcode.ANDI, Reg.T2, Reg.T0, new Imm(1));
        } else if (cast.value().type() == IrType.I8) {
            emit(MipsOpcode.ANDI, Reg.T2, Reg.T0, new Imm(0xff));
        } else {
            emit(MipsOpcode.MOVE, Reg.T2, Reg.T0);
        }
        storeRegister(cast.result(), Reg.T2);
    }

    private void lowerGep(IrGep gep) {
        IrType sourceType = gep.sourceType();
        IrType elementType = sourceType.isArray() ? sourceType.elementType() : sourceType;
        int indexPosition = sourceType.isArray() ? 1 : 0;
        if (sourceType.isArray()) {
            IrValue first = gep.indices().get(0);
            if (!(first instanceof IrConstant constant) || constant.value() != 0) {
                throw new UnsupportedOperationException("数组 GEP 的第一个下标必须为 0");
            }
        }
        loadOperand(gep.pointer(), Reg.T0);
        IrValue index = gep.indices().get(indexPosition);
        int elementSize = sizeOf(elementType);
        if (index instanceof IrConstant constant) {
            appendAddImmediate("$t2", "$t0", constant.value() * elementSize);
        } else {
            loadOperand(index, Reg.T1);
            if (elementSize == 4) {
                emit(MipsOpcode.SLL, Reg.T1, Reg.T1, new Imm(2));
            } else if (elementSize != 1) {
                emit(MipsOpcode.LI, Reg.T2, new Imm(elementSize));
                emit(MipsOpcode.MULT, Reg.T1, Reg.T2);
                emit(MipsOpcode.MFLO, Reg.T1);
            }
            emit(MipsOpcode.ADDU, Reg.T2, Reg.T0, Reg.T1);
        }
        storeRegister(gep.result(), Reg.T2);
    }

    private void lowerCall(IrCall call) {
        Reg[] argumentRegisters = {Reg.A0, Reg.A1, Reg.A2, Reg.A3};
        List<IrValue> arguments = call.arguments();
        for (int i = 0; i < arguments.size(); i++) {
            if (i < 4) {
                loadOperand(arguments.get(i), argumentRegisters[i]);
            } else {
                loadOperand(arguments.get(i), Reg.T0);
                appendStore(Reg.T0, (i - 4) * 4, Reg.FP);
            }
        }

        Integer syscall = runtimeSyscall(call.functionName());
        if (syscall != null) {
            emit(MipsOpcode.LI, Reg.V0, new Imm(syscall));
            emit(MipsOpcode.SYSCALL);
        } else {
            emit(MipsOpcode.JAL, new LabelRef(call.functionName()));
        }
        if (call.result() != null) {
            if (call.result().type() == IrType.I8) {
                emit(MipsOpcode.ANDI, Reg.V0, Reg.V0, new Imm(0xff));
            }
            storeRegister(call.result(), Reg.V0);
        }
    }

    private Integer runtimeSyscall(String name) {
        return switch (name) {
            case "put_int" -> 1;
            case "put_string" -> 4;
            case "get_int" -> 5;
            case "get_string" -> 8;
            case "put_char" -> 11;
            case "get_char" -> 12;
            default -> null;
        };
    }

    private void lowerReturn(IrReturn ret) {
        if (ret.value() != null) {
            loadOperand(ret.value(), Reg.V0);
        }
        if (function.name().equals("main")) {
            emit(MipsOpcode.LI, Reg.V0, new Imm(10));
            emit(MipsOpcode.SYSCALL);
            return;
        }
        emit(MipsOpcode.MOVE, MipsInstruction.FrameRole.EPILOGUE, Reg.SP, Reg.FP);
        if (frame.savedRaOffset >= 0) {
            appendLoad(Reg.RA, frame.savedRaOffset, Reg.SP);
        }
        if (frame.savedFpOffset >= 0) {
            appendLoad(Reg.FP, frame.savedFpOffset, Reg.SP);
        }
        if (frame.frameSize > 0) {
            appendAddImmediate(Reg.SP, Reg.SP, frame.frameSize);
        }
        emit(MipsOpcode.JR, Reg.RA);
    }

    private void loadOperand(IrValue value, String target) {
        loadOperand(value, new Reg(target));
    }

    private void loadOperand(IrValue value, Reg target) {
        if (value instanceof IrConstant constant) {
            emit(MipsOpcode.LI, target, new Imm(constant.value()));
        } else if (value instanceof IrRegister register) {
            Integer offset = frame.registerOffsets.get(register);
            if (offset == null) {
                throw new IllegalStateException("虚拟寄存器没有栈槽 " + register.name());
            }
            appendLoad(target, offset, Reg.FP);
        } else if (value instanceof IrGlobalVariable global) {
            emit(MipsOpcode.LA, target, new LabelRef(global.name()));
        } else {
            throw new UnsupportedOperationException("未知操作数 " + value.getClass().getSimpleName());
        }
    }

    private void storeRegister(IrRegister register, String source) {
        storeRegister(register, new Reg(source));
    }

    private void storeRegister(IrRegister register, Reg source) {
        Integer offset = frame.registerOffsets.get(register);
        if (offset == null) {
            throw new IllegalStateException("结果寄存器没有栈槽 " + register.name());
        }
        appendStore(source, offset, Reg.FP);
    }

    private boolean fitsImmediate(int value) {
        return value >= Short.MIN_VALUE && value <= Short.MAX_VALUE;
    }

    private void appendAddImmediate(String destination, String base, int offset) {
        appendAddImmediate(new Reg(destination), new Reg(base), offset);
    }

    private void appendAddImmediate(Reg destination, Reg base, int offset) {
        if (fitsImmediate(offset)) {
            emit(MipsOpcode.ADDIU, destination, base, new Imm(offset));
            return;
        }
        Reg temporary = destination.equals(base) ? Reg.T9 : destination;
        emit(MipsOpcode.LI, temporary, new Imm(offset));
        emit(MipsOpcode.ADDU, destination, base, temporary);
    }

    private void appendLoad(String target, int offset, String base) {
        appendLoad(new Reg(target), offset, new Reg(base));
    }

    private void appendLoad(Reg target, int offset, Reg base) {
        if (fitsImmediate(offset)) {
            emit(MipsOpcode.LW, target, new MemRef(base, offset));
            return;
        }
        emit(MipsOpcode.LI, Reg.T9, new Imm(offset));
        emit(MipsOpcode.ADDU, Reg.T9, base, Reg.T9);
        emit(MipsOpcode.LW, target, new MemRef(Reg.T9, 0));
    }

    private void appendStore(String source, int offset, String base) {
        appendStore(new Reg(source), offset, new Reg(base));
    }

    private void appendStore(Reg source, int offset, Reg base) {
        if (fitsImmediate(offset)) {
            emit(MipsOpcode.SW, source, new MemRef(base, offset));
            return;
        }
        emit(MipsOpcode.LI, Reg.T9, new Imm(offset));
        emit(MipsOpcode.ADDU, Reg.T9, base, Reg.T9);
        emit(MipsOpcode.SW, source, new MemRef(Reg.T9, 0));
    }

    private void emit(MipsOpcode opcode, MipsOperand... operands) {
        instructions.add(MipsInstruction.of(opcode, operands));
    }

    private void emit(MipsOpcode opcode, MipsInstruction.FrameRole role, MipsOperand... operands) {
        instructions.add(MipsInstruction.of(opcode, role, operands));
    }

    private Frame buildFrame(IrFunction function) {
        Frame result = new Frame();
        int maximumArguments = 0;
        boolean requiresRaSave = false;
        for (IrBasicBlock block : function.basicBlocks()) {
            for (IrInstruction instruction : block.instructions()) {
                if (instruction instanceof IrCall call) {
                    maximumArguments = Math.max(maximumArguments, call.arguments().size());
                    requiresRaSave |= runtimeSyscall(call.functionName()) == null;
                }
            }
        }
        int cursor = Math.max(0, maximumArguments - 4) * 4;
        for (IrRegister parameter : function.parameters()) {
            result.registerOffsets.put(parameter, cursor);
            cursor += 4;
        }
        for (IrBasicBlock block : function.basicBlocks()) {
            for (IrInstruction instruction : block.instructions()) {
                if (instruction instanceof IrAlloca alloca) {
                    cursor = align(cursor, alignmentOf(alloca.allocatedType()));
                    result.allocaOffsets.put(alloca, cursor);
                    cursor += sizeOf(alloca.allocatedType());
                }
                IrRegister register = instruction.definition().orElse(null);
                if (instruction instanceof IrCompare && fusedBranchComparisons.containsKey(register)) {
                    continue;
                }
                if (register != null && !result.registerOffsets.containsKey(register)) {
                    cursor = align(cursor, 4);
                    result.registerOffsets.put(register, cursor);
                    cursor += 4;
                }
            }
        }
        cursor = align(cursor, 4);
        result.savedFpOffset = -1;
        result.savedRaOffset = -1;
        if (!function.name().equals("main")) {
            result.savedFpOffset = cursor;
            cursor += 4;
            if (requiresRaSave) {
                result.savedRaOffset = cursor;
                cursor += 4;
            }
        }
        result.frameSize = align(cursor, 8);
        return result;
    }

    private boolean isWord(IrType type) {
        return type.isPointer() || type == IrType.I32;
    }

    private int sizeOf(IrType type) {
        return switch (type.kind()) {
            case VOID -> 0;
            case INTEGER -> Math.max(1, type.bits() / 8);
            case POINTER -> 4;
            case ARRAY -> type.arrayLength() * sizeOf(type.elementType());
        };
    }

    private int alignmentOf(IrType type) {
        if (type.isArray()) {
            return alignmentOf(type.elementType());
        }
        return type.isPointer() || type == IrType.I32 ? 4 : 1;
    }

    private int align(int value, int alignment) {
        return (value + alignment - 1) / alignment * alignment;
    }

    private String blockLabel(String label) {
        return function.name() + "__" + label;
    }

    private LabelRef blockRef(String label) {
        return new LabelRef(blockLabel(label));
    }
}
