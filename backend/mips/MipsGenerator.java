package backend.mips;

import backend.mips.mir.MirBasicBlock;
import backend.mips.mir.MirFrameInfo;
import backend.mips.mir.MirFunction;
import backend.mips.mir.MirImmediate;
import backend.mips.mir.MirInstruction;
import backend.mips.mir.MirLabel;
import backend.mips.mir.MirMemRef;
import backend.mips.mir.MirModule;
import backend.mips.mir.MirOperand;
import backend.mips.mir.RegisterRef;
import backend.mips.mir.VirtualReg;
import backend.mips.model.MipsData;
import backend.mips.model.MipsOpcode;
import backend.mips.model.Reg;
import backend.mips.model.StackSlot;
import ir.model.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// LLVM IR 到 MIPS 虚拟机器 IR 的指令选择。这里只选择指令和分配虚拟值，不决定最终物理寄存器。
public final class MipsGenerator {
    private static final Reg[] ARGUMENT_REGISTERS = {Reg.A0, Reg.A1, Reg.A2, Reg.A3};

    private static final class FramePlan {
        private final Map<IrAlloca, Integer> allocaOffsets = new HashMap<>();
        private int frameSize;
        private int savedFpOffset = -1;
        private int savedRaOffset = -1;
    }

    private IrFunction function;
    private FramePlan frame;
    private List<MirInstruction> instructions;
    private Map<IrRegister, VirtualReg> virtualRegisters;
    private int nextVirtual;
    private final Map<IrRegister, IrCompare> fusedBranchComparisons = new HashMap<>();

    public MirModule generate(IrModule module) {
        List<MipsData> data = new ArrayList<>();
        for (IrGlobalVariable global : module.globals()) {
            lowerGlobal(global, data);
        }
        List<MirInstruction> prelude = List.of(MirInstruction.of(MipsOpcode.J, new MirLabel("main")));
        List<MirFunction> functions = new ArrayList<>();
        for (IrFunction irFunction : module.functions()) {
            functions.add(lowerFunction(irFunction));
        }
        return new MirModule(data, prelude, functions);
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

    private MirFunction lowerFunction(IrFunction irFunction) {
        function = lowerPhis(irFunction);
        virtualRegisters = new LinkedHashMap<>();
        nextVirtual = 0;
        selectFusedBranchComparisons();
        frame = buildFrame(function);
        List<VirtualReg> parameters = new ArrayList<>();
        for (IrRegister parameter : function.parameters()) {
            parameters.add(virtual(parameter));
        }

        List<MirBasicBlock> blocks = new ArrayList<>();
        for (IrBasicBlock block : layoutBlocks(function)) {
            instructions = new ArrayList<>();
            for (IrInstruction instruction : block.instructions()) {
                lowerInstruction(instruction);
            }
            blocks.add(new MirBasicBlock(blockLabel(block.label()), instructions));
        }
        Map<String, StackSlot> allocas = new HashMap<>();
        frame.allocaOffsets.forEach((alloca, offset) ->
                allocas.put(alloca.result().name(), new StackSlot(offset)));
        MirFrameInfo frameInfo = new MirFrameInfo(frame.frameSize,
                frame.savedFpOffset, frame.savedRaOffset, allocas);
        MirFunction result = new MirFunction(function.name(), parameters, blocks, frameInfo);
        fusedBranchComparisons.clear();
        function = null;
        frame = null;
        instructions = null;
        virtualRegisters = null;
        return result;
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
            VirtualReg destination = virtual(alloca.result());
            addAddress(destination, Reg.FP, frame.allocaOffsets.get(alloca));
        } else if (instruction instanceof IrLoad load) {
            RegisterRef pointer = value(load.pointer());
            emit(isWord(load.result().type()) ? MipsOpcode.LW : MipsOpcode.LBU,
                    virtual(load.result()), new MirMemRef(pointer, 0));
        } else if (instruction instanceof IrStore store) {
            RegisterRef pointer = value(store.pointer());
            RegisterRef value = value(store.value());
            emit(isWord(store.value().type()) ? MipsOpcode.SW : MipsOpcode.SB,
                    value, new MirMemRef(pointer, 0));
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
            copyToVirtual(virtual(move.result()), move.value());
        } else if (instruction instanceof IrBranch branch) {
            IrCompare compare = fusedBranchComparisons.get(branch.condition());
            if (compare != null) {
                lowerCompareBranch(compare, branch.trueLabel(), branch.falseLabel());
            } else {
                RegisterRef condition = value(branch.condition());
                emit(MipsOpcode.BNE, condition, Reg.ZERO, new MirLabel(blockLabel(branch.trueLabel())));
                emit(MipsOpcode.J, new MirLabel(blockLabel(branch.falseLabel())));
            }
        } else if (instruction instanceof IrJump jump) {
            emit(MipsOpcode.J, new MirLabel(blockLabel(jump.targetLabel())));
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
        ComparePredicate predicate = compare.predicate();
        if ((predicate == ComparePredicate.EQ || predicate == ComparePredicate.NE)
                && left instanceof IrConstant constant && constant.value() == 0) {
            left = right;
            right = constant;
        }
        RegisterRef leftRegister = value(left);
        if (predicate == ComparePredicate.EQ || predicate == ComparePredicate.NE) {
            RegisterRef rightRegister = right instanceof IrConstant constant && constant.value() == 0
                    ? Reg.ZERO : value(right);
            emit(predicate == ComparePredicate.EQ ? MipsOpcode.BEQ : MipsOpcode.BNE,
                    leftRegister, rightRegister, new MirLabel(blockLabel(trueLabel)));
        } else {
            RegisterRef rightRegister = value(right);
            VirtualReg condition = newVirtual();
            boolean unsigned = left.type() == IrType.I8;
            MipsOpcode compareOpcode = unsigned ? MipsOpcode.SLTU : MipsOpcode.SLT;
            switch (predicate) {
                case SLT, ULT -> emit(compareOpcode, condition, leftRegister, rightRegister);
                case SGT, UGT -> emit(compareOpcode, condition, rightRegister, leftRegister);
                case SLE, ULE -> {
                    emit(compareOpcode, condition, rightRegister, leftRegister);
                    emit(MipsOpcode.BEQ, condition, Reg.ZERO, new MirLabel(blockLabel(trueLabel)));
                }
                case SGE, UGE -> {
                    emit(compareOpcode, condition, leftRegister, rightRegister);
                    emit(MipsOpcode.BEQ, condition, Reg.ZERO, new MirLabel(blockLabel(trueLabel)));
                }
                default -> throw new UnsupportedOperationException("未知比较 " + predicate);
            }
            if (predicate == ComparePredicate.SLT || predicate == ComparePredicate.ULT
                    || predicate == ComparePredicate.SGT || predicate == ComparePredicate.UGT) {
                emit(MipsOpcode.BNE, condition, Reg.ZERO, new MirLabel(blockLabel(trueLabel)));
            }
        }
        emit(MipsOpcode.J, new MirLabel(blockLabel(falseLabel)));
    }

    private void lowerBinary(IrBinary binary) {
        IrValue left = binary.left();
        IrValue right = binary.right();
        if (left instanceof IrConstant && !(right instanceof IrConstant)
                && (binary.opcode() == IrOpcode.ADD || binary.opcode() == IrOpcode.MUL
                || binary.opcode() == IrOpcode.AND)) {
            left = right;
            right = binary.left();
        }
        VirtualReg destination = virtual(binary.result());
        RegisterRef leftRegister = value(left);
        boolean immediate = right instanceof IrConstant;
        if (immediate) {
            IrConstant constant = (IrConstant) right;
            long negated = -(long) constant.value();
            switch (binary.opcode()) {
                case ADD -> {
                    if (fitsImmediate(constant.value())) {
                        emit(MipsOpcode.ADDIU, destination, leftRegister, immediate(constant.value()));
                        finishIntegerResult(binary.result(), destination);
                        return;
                    }
                }
                case SUB -> {
                    if (negated >= Short.MIN_VALUE && negated <= Short.MAX_VALUE) {
                        emit(MipsOpcode.ADDIU, destination, leftRegister, immediate((int) negated));
                        finishIntegerResult(binary.result(), destination);
                        return;
                    }
                }
                case SHL -> {
                    emit(MipsOpcode.SLL, destination, leftRegister, immediate(constant.value()));
                    finishIntegerResult(binary.result(), destination);
                    return;
                }
                case LSHR -> {
                    emit(MipsOpcode.SRL, destination, leftRegister, immediate(constant.value()));
                    finishIntegerResult(binary.result(), destination);
                    return;
                }
                case ASHR -> {
                    emit(MipsOpcode.SRA, destination, leftRegister, immediate(constant.value()));
                    finishIntegerResult(binary.result(), destination);
                    return;
                }
                case AND -> {
                    if (constant.value() >= 0 && constant.value() <= 0xffff) {
                        emit(MipsOpcode.ANDI, destination, leftRegister, immediate(constant.value()));
                        finishIntegerResult(binary.result(), destination);
                        return;
                    }
                }
                default -> {
                }
            }
        }
        RegisterRef rightRegister = value(right);
        lowerRegularBinary(binary.opcode(), destination, leftRegister, rightRegister);
        finishIntegerResult(binary.result(), destination);
    }

    private void finishIntegerResult(IrRegister result, VirtualReg destination) {
        if (result.type() == IrType.I8) {
            emit(MipsOpcode.ANDI, destination, destination, immediate(0xff));
        }
    }

    private void lowerRegularBinary(IrOpcode opcode, VirtualReg destination,
                                    RegisterRef left, RegisterRef right) {
        switch (opcode) {
            case ADD -> emit(MipsOpcode.ADDU, destination, left, right);
            case SUB -> emit(MipsOpcode.SUBU, destination, left, right);
            case MUL -> {
                emit(MipsOpcode.MULT, left, right);
                emit(MipsOpcode.MFLO, destination);
            }
            case SDIV, SREM -> {
                emit(MipsOpcode.DIV, left, right);
                emit(opcode == IrOpcode.SDIV ? MipsOpcode.MFLO : MipsOpcode.MFHI, destination);
            }
            case UDIV, UREM -> {
                emit(MipsOpcode.DIVU, left, right);
                emit(opcode == IrOpcode.UDIV ? MipsOpcode.MFLO : MipsOpcode.MFHI, destination);
            }
            case AND -> emit(MipsOpcode.AND, destination, left, right);
            case XOR -> emit(MipsOpcode.XOR, destination, left, right);
            default -> throw new UnsupportedOperationException("未知二元运算 " + opcode);
        }
    }

    private void lowerCompare(IrCompare compare) {
        IrValue left = compare.left();
        IrValue right = compare.right();
        ComparePredicate predicate = compare.predicate();
        if ((predicate == ComparePredicate.EQ || predicate == ComparePredicate.NE)
                && left instanceof IrConstant constant && constant.value() == 0) {
            left = right;
            right = constant;
        }
        RegisterRef leftRegister = value(left);
        boolean zeroCompare = (predicate == ComparePredicate.EQ || predicate == ComparePredicate.NE)
                && right instanceof IrConstant constant && constant.value() == 0;
        RegisterRef rightRegister = zeroCompare ? Reg.ZERO : value(right);
        VirtualReg destination = virtual(compare.result());
        boolean unsigned = left.type() == IrType.I8;
        MipsOpcode signedCompare = unsigned ? MipsOpcode.SLTU : MipsOpcode.SLT;
        switch (predicate) {
            case EQ -> {
                if (zeroCompare) {
                    emit(MipsOpcode.SLTIU, destination, leftRegister, immediate(1));
                } else {
                    emit(MipsOpcode.XOR, destination, leftRegister, rightRegister);
                    emit(MipsOpcode.SLTIU, destination, destination, immediate(1));
                }
            }
            case NE -> {
                if (zeroCompare) {
                    emit(MipsOpcode.SLTU, destination, Reg.ZERO, leftRegister);
                } else {
                    emit(MipsOpcode.XOR, destination, leftRegister, rightRegister);
                    emit(MipsOpcode.SLTU, destination, Reg.ZERO, destination);
                }
            }
            case SLT, ULT -> emit(signedCompare, destination, leftRegister, rightRegister);
            case SGT, UGT -> emit(signedCompare, destination, rightRegister, leftRegister);
            case SLE, ULE -> {
                emit(signedCompare, destination, rightRegister, leftRegister);
                emit(MipsOpcode.XORI, destination, destination, immediate(1));
            }
            case SGE, UGE -> {
                emit(signedCompare, destination, leftRegister, rightRegister);
                emit(MipsOpcode.XORI, destination, destination, immediate(1));
            }
        }
    }

    private void lowerCast(IrCast cast) {
        VirtualReg destination = virtual(cast.result());
        RegisterRef source = value(cast.value());
        if (cast.targetType() == IrType.I8) {
            emit(MipsOpcode.ANDI, destination, source, immediate(0xff));
        } else if (cast.targetType() == IrType.I1 && cast.opcode() == CastOpcode.TRUNC) {
            emit(MipsOpcode.ANDI, destination, source, immediate(1));
        } else if (cast.value().type() == IrType.I8) {
            emit(MipsOpcode.ANDI, destination, source, immediate(0xff));
        } else {
            emit(MipsOpcode.MOVE, destination, source);
        }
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
        VirtualReg destination = virtual(gep.result());
        RegisterRef base = value(gep.pointer());
        IrValue index = gep.indices().get(indexPosition);
        int elementSize = sizeOf(elementType);
        if (index instanceof IrConstant constant) {
            addAddress(destination, base, constant.value() * elementSize);
            return;
        }
        RegisterRef indexRegister = value(index);
        RegisterRef scaled = indexRegister;
        if (elementSize == 4) {
            VirtualReg shifted = newVirtual();
            emit(MipsOpcode.SLL, shifted, indexRegister, immediate(2));
            scaled = shifted;
        } else if (elementSize != 1) {
            VirtualReg factor = newVirtual();
            VirtualReg product = newVirtual();
            emit(MipsOpcode.LI, factor, immediate(elementSize));
            emit(MipsOpcode.MULT, indexRegister, factor);
            emit(MipsOpcode.MFLO, product);
            scaled = product;
        }
        emit(MipsOpcode.ADDU, destination, base, scaled);
    }

    private void lowerCall(IrCall call) {
        List<IrValue> arguments = call.arguments();
        for (int i = 0; i < arguments.size(); i++) {
            if (i < ARGUMENT_REGISTERS.length) {
                copyToPhysical(arguments.get(i), ARGUMENT_REGISTERS[i]);
            } else {
                storeAtFrameOffset(value(arguments.get(i)), (i - 4) * 4);
            }
        }
        Integer syscall = runtimeSyscall(call.functionName());
        if (syscall != null) {
            emit(MipsOpcode.LI, Reg.V0, immediate(syscall));
            emit(MipsOpcode.SYSCALL);
        } else {
            emit(MipsOpcode.JAL, new MirLabel(call.functionName()));
        }
        if (call.result() != null) {
            if (call.result().type() == IrType.I8) {
                emit(MipsOpcode.ANDI, Reg.V0, Reg.V0, immediate(0xff));
            }
            emit(MipsOpcode.MOVE, virtual(call.result()), Reg.V0);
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
            copyToPhysical(ret.value(), Reg.V0);
        }
        if (function.name().equals("main")) {
            emit(MipsOpcode.LI, Reg.V0, immediate(10));
            emit(MipsOpcode.SYSCALL);
        } else {
            emit(MipsOpcode.JR, Reg.RA);
        }
    }

    private RegisterRef value(IrValue value) {
        if (value instanceof IrRegister register) {
            return virtual(register);
        }
        if (value instanceof IrConstant constant) {
            if (constant.value() == 0) {
                return Reg.ZERO;
            }
            VirtualReg result = newVirtual();
            emit(MipsOpcode.LI, result, immediate(constant.value()));
            return result;
        }
        if (value instanceof IrGlobalVariable global) {
            VirtualReg result = newVirtual();
            emit(MipsOpcode.LA, result, new MirLabel(global.name()));
            return result;
        }
        throw new UnsupportedOperationException("未知操作数 " + value.getClass().getSimpleName());
    }

    private void copyToVirtual(VirtualReg destination, IrValue value) {
        if (value instanceof IrConstant constant) {
            emit(MipsOpcode.LI, destination, immediate(constant.value()));
        } else if (value instanceof IrGlobalVariable global) {
            emit(MipsOpcode.LA, destination, new MirLabel(global.name()));
        } else {
            RegisterRef source = value(value);
            if (!destination.equals(source)) {
                emit(MipsOpcode.MOVE, destination, source);
            }
        }
    }

    private void copyToPhysical(IrValue value, Reg destination) {
        if (value instanceof IrConstant constant) {
            emit(MipsOpcode.LI, destination, immediate(constant.value()));
        } else if (value instanceof IrGlobalVariable global) {
            emit(MipsOpcode.LA, destination, new MirLabel(global.name()));
        } else {
            emit(MipsOpcode.MOVE, destination, value(value));
        }
    }

    private void addAddress(VirtualReg destination, RegisterRef base, int offset) {
        if (fitsImmediate(offset)) {
            emit(MipsOpcode.ADDIU, destination, base, immediate(offset));
            return;
        }
        VirtualReg displacement = newVirtual();
        emit(MipsOpcode.LI, displacement, immediate(offset));
        emit(MipsOpcode.ADDU, destination, base, displacement);
    }

    private void storeAtFrameOffset(RegisterRef value, int offset) {
        if (fitsImmediate(offset)) {
            emit(MipsOpcode.SW, value, new MirMemRef(Reg.FP, offset));
            return;
        }
        VirtualReg address = newVirtual();
        emit(MipsOpcode.LI, address, immediate(offset));
        emit(MipsOpcode.ADDU, address, Reg.FP, address);
        emit(MipsOpcode.SW, value, new MirMemRef(address, 0));
    }

    private VirtualReg virtual(IrRegister register) {
        return virtualRegisters.computeIfAbsent(register, ignored -> newVirtual());
    }

    private VirtualReg newVirtual() {
        return new VirtualReg("%v" + nextVirtual++);
    }

    private MirImmediate immediate(int value) {
        return new MirImmediate(value);
    }

    private void emit(MipsOpcode opcode, MirOperand... operands) {
        instructions.add(MirInstruction.of(opcode, operands));
    }

    private FramePlan buildFrame(IrFunction function) {
        FramePlan result = new FramePlan();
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
        for (IrBasicBlock block : function.basicBlocks()) {
            for (IrInstruction instruction : block.instructions()) {
                if (instruction instanceof IrAlloca alloca) {
                    cursor = align(cursor, alignmentOf(alloca.allocatedType()));
                    result.allocaOffsets.put(alloca, cursor);
                    cursor += sizeOf(alloca.allocatedType());
                }
            }
        }
        cursor = align(cursor, 4);
        // 固定栈帧以 sp 为基址；只有确实发起调用的函数才需要保存 ra。
        if (!function.name().equals("main") && requiresRaSave) {
            result.savedRaOffset = cursor;
            cursor += 4;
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

    private boolean fitsImmediate(int value) {
        return value >= Short.MIN_VALUE && value <= Short.MAX_VALUE;
    }

    private String blockLabel(String label) {
        return function.name() + "__" + label;
    }
}
