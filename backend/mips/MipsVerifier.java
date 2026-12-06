package backend.mips;

import backend.mips.model.*;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 在生成和每个机器级 Pass 后检查结构，错误不延迟到文本汇编阶段。
public final class MipsVerifier {
    private MipsVerifier() {
    }

    public static void verify(MipsModule module) {
        Set<String> dataLabels = new HashSet<>();
        for (MipsData data : module.data()) {
            if (data.kind() == MipsData.Kind.LABEL && !dataLabels.add(data.label())) {
                throw new IllegalStateException("重复数据标签: " + data.label());
            }
        }

        Set<String> blockLabels = new HashSet<>();
        Set<String> functionNames = new HashSet<>();
        for (MipsFunction function : module.functions()) {
            if (!functionNames.add(function.name())) {
                throw new IllegalStateException("重复函数: " + function.name());
            }
            verifyFrame(function);
            if (function.blocks().isEmpty() || !function.blocks().get(0).label().equals(function.name())) {
                throw new IllegalStateException("函数入口块无效: " + function.name());
            }
            for (MipsBasicBlock block : function.blocks()) {
                if (!blockLabels.add(block.label())) {
                    throw new IllegalStateException("重复代码标签: " + block.label());
                }
            }
        }

        for (MipsInstruction instruction : module.prelude()) {
            verifyInstruction(instruction);
            if (instruction.opcode() == MipsOpcode.J
                    && !functionNames.contains(instruction.label(0).name())) {
                throw new IllegalStateException("入口跳转目标不存在: " + instruction.label(0).name());
            }
        }
        for (MipsFunction function : module.functions()) {
            Set<String> localLabels = new HashSet<>();
            function.blocks().forEach(block -> localLabels.add(block.label()));
            int prologues = 0;
            int epilogues = 0;
            for (MipsBasicBlock block : function.blocks()) {
                for (MipsInstruction instruction : block.instructions()) {
                    verifyInstruction(instruction);
                    if (instruction.isBranch() || instruction.opcode() == MipsOpcode.J) {
                        String target = instruction.branchTarget().name();
                        if (!localLabels.contains(target)) {
                            throw new IllegalStateException(function.name() + " 的跳转目标不存在: " + target);
                        }
                    }
                    if (instruction.frameRole() == MipsInstruction.FrameRole.PROLOGUE) {
                        prologues++;
                    } else if (instruction.frameRole() == MipsInstruction.FrameRole.EPILOGUE) {
                        epilogues++;
                    }
                }
            }
            if (prologues != 1) {
                throw new IllegalStateException(function.name() + " 应有且仅有一个 prologue 标记");
            }
            if (!function.name().equals("main") && epilogues == 0) {
                throw new IllegalStateException(function.name() + " 缺少 epilogue 标记");
            }
        }
    }

    private static void verifyFrame(MipsFunction function) {
        FrameInfo frame = function.frameInfo();
        if (!frame.known()) {
            throw new IllegalStateException("缺少栈帧信息: " + function.name());
        }
        if (frame.frameSize() % 8 != 0) {
            throw new IllegalStateException(function.name() + " 栈帧未按 8 字节对齐");
        }
        verifySlotMap(function.name(), frame, frame.registerSlots());
        verifySlotMap(function.name(), frame, frame.allocaSlots());
        verifySavedSlot(function.name(), frame.frameSize(), frame.savedFpOffset());
        verifySavedSlot(function.name(), frame.frameSize(), frame.savedRaOffset());
    }

    private static void verifySlotMap(String function, FrameInfo frame,
                                      Map<String, StackSlot> slots) {
        for (Map.Entry<String, StackSlot> entry : slots.entrySet()) {
            StackSlot slot = entry.getValue();
            if (slot.offset() < 0 || slot.offset() >= frame.frameSize()) {
                throw new IllegalStateException(function + " 的栈槽越界: " + entry.getKey());
            }
        }
    }

    private static void verifySavedSlot(String function, int frameSize, int offset) {
        if (offset < -1 || offset >= frameSize) {
            throw new IllegalStateException(function + " 的保存寄存器栈槽越界: " + offset);
        }
    }

    private static void verifyInstruction(MipsInstruction instruction) {
        MipsOpcode op = instruction.opcode();
        switch (op) {
            case MOVE -> shape(instruction, Reg.class, Reg.class);
            case LI -> shape(instruction, Reg.class, Imm.class);
            case LA -> shape(instruction, Reg.class, LabelRef.class);
            case LW, LBU -> shape(instruction, Reg.class, MemRef.class);
            case SW, SB -> shape(instruction, Reg.class, MemRef.class);
            case ADDIU, XORI, ANDI, SLTIU, SLL, SRL, SRA ->
                    shape(instruction, Reg.class, Reg.class, Imm.class);
            case ADDU, SUBU, XOR, AND, SLT, SLTU ->
                    shape(instruction, Reg.class, Reg.class, Reg.class);
            case MULT, MULTU, DIV, DIVU -> shape(instruction, Reg.class, Reg.class);
            case BNE, BEQ -> shape(instruction, Reg.class, Reg.class, LabelRef.class);
            case J, JAL -> shape(instruction, LabelRef.class);
            case JR, MFLO, MFHI -> shape(instruction, Reg.class);
            case SYSCALL -> shape(instruction);
        }
        if (instruction.frameRole() != MipsInstruction.FrameRole.NONE) {
            boolean prologue = instruction.frameRole() == MipsInstruction.FrameRole.PROLOGUE
                    && instruction.operands().equals(List.of(Reg.FP, Reg.SP));
            boolean epilogue = instruction.frameRole() == MipsInstruction.FrameRole.EPILOGUE
                    && instruction.operands().equals(List.of(Reg.SP, Reg.FP));
            if (op != MipsOpcode.MOVE || (!prologue && !epilogue)) {
                throw new IllegalStateException("栈帧角色标记附着在错误指令上: " + instruction.format());
            }
        }
    }

    @SafeVarargs
    private static void shape(MipsInstruction instruction,
                              Class<? extends MipsOperand>... expected) {
        if (instruction.operands().size() != expected.length) {
            throw new IllegalStateException("操作数数量错误: " + instruction.format());
        }
        for (int i = 0; i < expected.length; i++) {
            if (!expected[i].isInstance(instruction.operand(i))) {
                throw new IllegalStateException("操作数类型错误: " + instruction.format()
                        + "，第 " + i + " 项应为 " + expected[i].getSimpleName());
            }
        }
    }
}
