package backend.mips;

import ir.model.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 朴素的 LLVM IR 到 MIPS 后端 虚拟寄存器全部栈化 物理寄存器按指令使用
public final class MipsGenerator {
    private static final class Frame {
        private final Map<IrRegister, Integer> registerOffsets = new HashMap<>();
        private final Map<IrAlloca, Integer> allocaOffsets = new HashMap<>();
        private int frameSize;
        private int savedFpOffset;
        private int savedRaOffset;
    }

    private StringBuilder output;
    private IrFunction function;
    private Frame frame;
    private final Map<IrRegister, IrCompare> fusedBranchComparisons = new HashMap<>();

    public String generate(IrModule module) {
        output = new StringBuilder();
        output.append(".data\n");
        for (IrGlobalVariable global : module.globals()) {
            printGlobal(global);
        }
        output.append("\n.text\n    j main\n");
        for (IrFunction irFunction : module.functions()) {
            printFunction(irFunction);
        }
        return output.toString();
    }

    // 数据区输出
    private void printGlobal(IrGlobalVariable global) {
        if (alignmentOf(global.valueType()) == 4) {
            output.append(".align 2\n");
        }
        output.append(global.name()).append(":\n");
        int size = sizeOf(global.valueType());
        if (global.isZeroInitialized()) {
            output.append("    .space ").append(size).append('\n');
            return;
        }
        if (!global.valueType().isArray()) {
            IrConstant value = global.initializer().get(0);
            output.append("    ").append(directive(value.type())).append(' ')
                    .append(value.value()).append('\n');
            return;
        }
        output.append("    ").append(directive(global.valueType().elementType())).append(' ');
        List<IrConstant> values = global.initializer();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                output.append(", ");
            }
            output.append(values.get(i).value());
        }
        output.append('\n');
    }

    // 函数与栈帧
    private void printFunction(IrFunction irFunction) {
        function = lowerPhis(irFunction);
        selectFusedBranchComparisons();
        frame = buildFrame(function);
        output.append('\n').append(function.name()).append(":\n");
        if (frame.frameSize > 0) {
            appendAddImmediate("$sp", "$sp", -frame.frameSize);
        }
        if (frame.savedRaOffset >= 0) {
            appendStore("$ra", frame.savedRaOffset, "$sp");
        }
        if (frame.savedFpOffset >= 0) {
            appendStore("$fp", frame.savedFpOffset, "$sp");
        }
        output.append("    move $fp, $sp\n");

        List<IrRegister> parameters = function.parameters();
        String[] argumentRegisters = {"$a0", "$a1", "$a2", "$a3"};
        for (int i = 0; i < parameters.size(); i++) {
            int target = frame.registerOffsets.get(parameters.get(i));
            if (i < 4) {
                appendStore(argumentRegisters[i], target, "$fp");
            } else {
                int source = frame.frameSize + (i - 4) * 4;
                appendLoad("$t0", source, "$fp");
                appendStore("$t0", target, "$fp");
            }
        }

        for (IrBasicBlock block : layoutBlocks(function)) {
            output.append(blockLabel(block.label())).append(":\n");
            for (IrInstruction instruction : block.instructions()) {
                printInstruction(instruction);
            }
        }
        fusedBranchComparisons.clear();
        function = null;
        frame = null;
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

    // 优先把跳转目标放在下一位置，为后续消除无条件跳转创造落点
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

    // Phi 在前驱末端降为并行 Move；循环复制先用临时寄存器保存旧值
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

    // 指令翻译
    private void printInstruction(IrInstruction instruction) {
        if (instruction instanceof IrAlloca alloca) {
            int offset = frame.allocaOffsets.get(alloca);
            appendAddImmediate("$t0", "$fp", offset);
            storeRegister(alloca.result(), "$t0");
        } else if (instruction instanceof IrLoad load) {
            loadOperand(load.pointer(), "$t0");
            output.append("    ").append(isWord(load.result().type()) ? "lw" : "lbu")
                    .append(" $t1, 0($t0)\n");
            storeRegister(load.result(), "$t1");
        } else if (instruction instanceof IrStore store) {
            loadOperand(store.value(), "$t0");
            loadOperand(store.pointer(), "$t1");
            output.append("    ").append(isWord(store.value().type()) ? "sw" : "sb")
                    .append(" $t0, 0($t1)\n");
        } else if (instruction instanceof IrBinary binary) {
            printBinary(binary);
        } else if (instruction instanceof IrCompare compare) {
            if (!fusedBranchComparisons.containsKey(compare.result())) {
                printCompare(compare);
            }
        } else if (instruction instanceof IrCast cast) {
            printCast(cast);
        } else if (instruction instanceof IrGep gep) {
            printGep(gep);
        } else if (instruction instanceof IrCall call) {
            printCall(call);
        } else if (instruction instanceof IrMove move) {
            loadOperand(move.value(), "$t0");
            storeRegister(move.result(), "$t0");
        } else if (instruction instanceof IrBranch branch) {
            IrCompare compare = fusedBranchComparisons.get(branch.condition());
            if (compare != null) {
                printCompareBranch(compare, branch.trueLabel(), branch.falseLabel());
            } else {
                loadOperand(branch.condition(), "$t0");
                output.append("    bne $t0, $zero, ").append(blockLabel(branch.trueLabel()))
                        .append('\n');
                output.append("    j ").append(blockLabel(branch.falseLabel())).append('\n');
            }
        } else if (instruction instanceof IrJump jump) {
            output.append("    j ").append(blockLabel(jump.targetLabel())).append('\n');
        } else if (instruction instanceof IrReturn ret) {
            printReturn(ret);
        } else {
            throw new UnsupportedOperationException(
                    "未知 MIPS 输入指令 " + instruction.getClass().getSimpleName());
        }
    }

    private void printCompareBranch(IrCompare compare, String trueLabel, String falseLabel) {
        IrValue left = compare.left();
        IrValue right = compare.right();
        String predicate = compare.predicate();
        if ((predicate.equals("eq") || predicate.equals("ne"))
                && left instanceof IrConstant constant && constant.value() == 0) {
            left = right;
            right = constant;
        }
        loadOperand(left, "$t0");
        if (predicate.equals("eq") || predicate.equals("ne")) {
            String rightRegister = "$t1";
            if (right instanceof IrConstant constant && constant.value() == 0) {
                rightRegister = "$zero";
            } else {
                loadOperand(right, "$t1");
            }
            output.append(predicate.equals("eq") ? "    beq " : "    bne ")
                    .append("$t0, ").append(rightRegister).append(", ")
                    .append(blockLabel(trueLabel)).append('\n');
        } else {
            loadOperand(right, "$t1");
            boolean unsigned = left.type() == IrType.I8;
            switch (predicate) {
                case "slt", "ult" -> output.append(unsigned ? "    sltu " : "    slt ")
                        .append("$t2, $t0, $t1\n    bne $t2, $zero, ")
                        .append(blockLabel(trueLabel)).append('\n');
                case "sgt", "ugt" -> output.append(unsigned ? "    sltu " : "    slt ")
                        .append("$t2, $t1, $t0\n    bne $t2, $zero, ")
                        .append(blockLabel(trueLabel)).append('\n');
                case "sle", "ule" -> output.append(unsigned ? "    sltu " : "    slt ")
                        .append("$t2, $t1, $t0\n    beq $t2, $zero, ")
                        .append(blockLabel(trueLabel)).append('\n');
                case "sge", "uge" -> output.append(unsigned ? "    sltu " : "    slt ")
                        .append("$t2, $t0, $t1\n    beq $t2, $zero, ")
                        .append(blockLabel(trueLabel)).append('\n');
                default -> throw new UnsupportedOperationException("未知比较 " + predicate);
            }
        }
        output.append("    j ").append(blockLabel(falseLabel)).append('\n');
    }

    private void printBinary(IrBinary binary) {
        IrValue left = binary.left();
        IrValue right = binary.right();
        if (left instanceof IrConstant && !(right instanceof IrConstant)
                && (binary.opcode().equals("add") || binary.opcode().equals("mul")
                || binary.opcode().equals("and"))) {
            left = right;
            right = binary.left();
        }
        loadOperand(left, "$t0");
        if (right instanceof IrConstant constant) {
            long negated = -(long) constant.value();
            switch (binary.opcode()) {
                case "add" -> {
                    if (fitsImmediate(constant.value())) {
                        output.append("    addiu $t2, $t0, ").append(constant.value()).append('\n');
                    } else {
                        loadOperand(right, "$t1");
                        printRegularBinary(binary.opcode());
                    }
                }
                case "sub" -> {
                    if (negated >= Short.MIN_VALUE && negated <= Short.MAX_VALUE) {
                        output.append("    addiu $t2, $t0, ").append(negated).append('\n');
                    } else {
                        loadOperand(right, "$t1");
                        printRegularBinary(binary.opcode());
                    }
                }
                case "shl" -> output.append("    sll $t2, $t0, ")
                        .append(constant.value()).append('\n');
                case "lshr" -> output.append("    srl $t2, $t0, ")
                        .append(constant.value()).append('\n');
                case "ashr" -> output.append("    sra $t2, $t0, ")
                        .append(constant.value()).append('\n');
                case "and" -> {
                    if (constant.value() >= 0 && constant.value() <= 0xffff) {
                        output.append("    andi $t2, $t0, ").append(constant.value()).append('\n');
                    } else {
                        loadOperand(right, "$t1");
                        printRegularBinary(binary.opcode());
                    }
                }
                default -> {
                    loadOperand(right, "$t1");
                    printRegularBinary(binary.opcode());
                }
            }
        } else {
            loadOperand(right, "$t1");
            printRegularBinary(binary.opcode());
        }
        if (binary.result().type() == IrType.I8) {
            output.append("    andi $t2, $t2, 0xff\n");
        }
        storeRegister(binary.result(), "$t2");
    }

    private void printRegularBinary(String opcode) {
        switch (opcode) {
            case "add" -> output.append("    addu $t2, $t0, $t1\n");
            case "sub" -> output.append("    subu $t2, $t0, $t1\n");
            case "mul" -> output.append("    mult $t0, $t1\n    mflo $t2\n");
            case "mulhu" -> output.append("    multu $t0, $t1\n    mfhi $t2\n");
            case "sdiv" -> output.append("    div $t0, $t1\n    mflo $t2\n");
            case "srem" -> output.append("    div $t0, $t1\n    mfhi $t2\n");
            case "udiv" -> output.append("    divu $t0, $t1\n    mflo $t2\n");
            case "urem" -> output.append("    divu $t0, $t1\n    mfhi $t2\n");
            case "and" -> output.append("    and $t2, $t0, $t1\n");
            case "xor" -> output.append("    xor $t2, $t0, $t1\n");
            default -> throw new UnsupportedOperationException("未知二元运算 " + opcode);
        }
    }

    private void printCompare(IrCompare compare) {
        IrValue left = compare.left();
        IrValue right = compare.right();
        String predicate = compare.predicate();
        if ((predicate.equals("eq") || predicate.equals("ne"))
                && left instanceof IrConstant constant && constant.value() == 0) {
            left = right;
            right = constant;
        }
        loadOperand(left, "$t0");
        boolean zeroCompare = (predicate.equals("eq") || predicate.equals("ne"))
                && right instanceof IrConstant constant && constant.value() == 0;
        if (!zeroCompare) {
            loadOperand(right, "$t1");
        }
        boolean unsigned = left.type() == IrType.I8;
        switch (predicate) {
            case "eq" -> {
                if (zeroCompare) {
                    output.append("    sltiu $t2, $t0, 1\n");
                } else {
                    output.append("    xor $t2, $t0, $t1\n    sltiu $t2, $t2, 1\n");
                }
            }
            case "ne" -> {
                if (zeroCompare) {
                    output.append("    sltu $t2, $zero, $t0\n");
                } else {
                    output.append("    xor $t2, $t0, $t1\n    sltu $t2, $zero, $t2\n");
                }
            }
            case "slt", "ult" -> output.append("    ")
                    .append(unsigned ? "sltu" : "slt").append(" $t2, $t0, $t1\n");
            case "sgt", "ugt" -> output.append("    ")
                    .append(unsigned ? "sltu" : "slt").append(" $t2, $t1, $t0\n");
            case "sle", "ule" -> {
                output.append("    ").append(unsigned ? "sltu" : "slt")
                        .append(" $t2, $t1, $t0\n");
                output.append("    xori $t2, $t2, 1\n");
            }
            case "sge", "uge" -> {
                output.append("    ").append(unsigned ? "sltu" : "slt")
                        .append(" $t2, $t0, $t1\n");
                output.append("    xori $t2, $t2, 1\n");
            }
            default -> throw new UnsupportedOperationException("未知比较 " + predicate);
        }
        storeRegister(compare.result(), "$t2");
    }

    private void printCast(IrCast cast) {
        loadOperand(cast.value(), "$t0");
        if (cast.targetType() == IrType.I8) {
            output.append("    andi $t2, $t0, 0xff\n");
        } else if (cast.targetType() == IrType.I1 && cast.opcode().equals("trunc")) {
            output.append("    andi $t2, $t0, 1\n");
        } else if (cast.value().type() == IrType.I8) {
            output.append("    andi $t2, $t0, 0xff\n");
        } else {
            output.append("    move $t2, $t0\n");
        }
        storeRegister(cast.result(), "$t2");
    }

    private void printGep(IrGep gep) {
        IrType sourceType = gep.sourceType();
        IrType elementType = sourceType.isArray() ? sourceType.elementType() : sourceType;
        int indexPosition = sourceType.isArray() ? 1 : 0;
        if (sourceType.isArray()) {
            IrValue first = gep.indices().get(0);
            if (!(first instanceof IrConstant constant) || constant.value() != 0) {
                throw new UnsupportedOperationException("数组 GEP 的第一个下标必须为 0");
            }
        }
        loadOperand(gep.pointer(), "$t0");
        IrValue index = gep.indices().get(indexPosition);
        int elementSize = sizeOf(elementType);
        if (index instanceof IrConstant constant) {
            appendAddImmediate("$t2", "$t0", constant.value() * elementSize);
        } else {
            loadOperand(index, "$t1");
            if (elementSize == 4) {
                output.append("    sll $t1, $t1, 2\n");
            } else if (elementSize != 1) {
                output.append("    li $t2, ").append(elementSize).append('\n');
                output.append("    mult $t1, $t2\n    mflo $t1\n");
            }
            output.append("    addu $t2, $t0, $t1\n");
        }
        storeRegister(gep.result(), "$t2");
    }

    private void printCall(IrCall call) {
        String[] argumentRegisters = {"$a0", "$a1", "$a2", "$a3"};
        List<IrValue> arguments = call.arguments();
        for (int i = 0; i < arguments.size(); i++) {
            if (i < 4) {
                loadOperand(arguments.get(i), argumentRegisters[i]);
            } else {
                loadOperand(arguments.get(i), "$t0");
                appendStore("$t0", (i - 4) * 4, "$fp");
            }
        }

        Integer syscall = runtimeSyscall(call.functionName());
        if (syscall != null) {
            output.append("    li $v0, ").append(syscall).append("\n    syscall\n");
        } else {
            output.append("    jal ").append(call.functionName()).append('\n');
        }
        if (call.result() != null) {
            if (call.result().type() == IrType.I8) {
                output.append("    andi $v0, $v0, 0xff\n");
            }
            storeRegister(call.result(), "$v0"); // save v0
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

    private void printReturn(IrReturn ret) {
        if (ret.value() != null) {
            loadOperand(ret.value(), "$v0");
        }
        if (function.name().equals("main")) {
            output.append("    li $v0, 10\n    syscall\n");
            return;
        }
        output.append("    move $sp, $fp\n");
        if (frame.savedRaOffset >= 0) {
            appendLoad("$ra", frame.savedRaOffset, "$sp");
        }
        if (frame.savedFpOffset >= 0) {
            appendLoad("$fp", frame.savedFpOffset, "$sp");
        }
        if (frame.frameSize > 0) {
            appendAddImmediate("$sp", "$sp", frame.frameSize);
        }
        output.append("    jr $ra\n");
    }

    private void loadOperand(IrValue value, String target) {
        if (value instanceof IrConstant constant) {
            output.append("    li ").append(target).append(", ").append(constant.value()).append('\n');
        } else if (value instanceof IrRegister register) {
            Integer offset = frame.registerOffsets.get(register);
            if (offset == null) {
                throw new IllegalStateException("虚拟寄存器没有栈槽 " + register.name());
            }
            appendLoad(target, offset, "$fp");
        } else if (value instanceof IrGlobalVariable global) {
            output.append("    la ").append(target).append(", ").append(global.name()).append('\n');
        } else {
            throw new UnsupportedOperationException("未知操作数 " + value.getClass().getSimpleName());
        }
    }

    private void storeRegister(IrRegister register, String source) {
        Integer offset = frame.registerOffsets.get(register);
        if (offset == null) {
            throw new IllegalStateException("结果寄存器没有栈槽 " + register.name());
        }
        appendStore(source, offset, "$fp");
    }

    private boolean fitsImmediate(int value) {
        return value >= Short.MIN_VALUE && value <= Short.MAX_VALUE;
    }

    private void appendAddImmediate(String destination, String base, int offset) {
        if (fitsImmediate(offset)) {
            output.append("    addiu ").append(destination).append(", ")
                    .append(base).append(", ").append(offset).append('\n');
            return;
        }
        String temporary = destination.equals(base) ? "$t9" : destination;
        output.append("    li ").append(temporary).append(", ").append(offset).append('\n');
        output.append("    addu ").append(destination).append(", ").append(base)
                .append(", ").append(temporary).append('\n');
    }

    private void appendLoad(String target, int offset, String base) {
        if (fitsImmediate(offset)) {
            output.append("    lw ").append(target).append(", ").append(offset)
                    .append('(').append(base).append(")\n");
            return;
        }
        output.append("    li $t9, ").append(offset).append('\n');
        output.append("    addu $t9, ").append(base).append(", $t9\n");
        output.append("    lw ").append(target).append(", 0($t9)\n");
    }

    private void appendStore(String source, int offset, String base) {
        if (fitsImmediate(offset)) {
            output.append("    sw ").append(source).append(", ").append(offset)
                    .append('(').append(base).append(")\n");
            return;
        }
        output.append("    li $t9, ").append(offset).append('\n');
        output.append("    addu $t9, ").append(base).append(", $t9\n");
        output.append("    sw ").append(source).append(", 0($t9)\n");
    }

    // 栈帧分配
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

    private String directive(IrType type) {
        return type == IrType.I32 ? ".word" : ".byte";
    }

    private String blockLabel(String label) {
        return function.name() + "__" + label;
    }
}
