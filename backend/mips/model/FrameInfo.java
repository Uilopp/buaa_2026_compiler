package backend.mips.model;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public record FrameInfo(int frameSize, int savedFpOffset, int savedRaOffset,
                        Map<String, StackSlot> registerSlots,
                        Map<String, StackSlot> allocaSlots) {
    public FrameInfo {
        if (frameSize < -1) {
            throw new IllegalArgumentException("非法栈帧大小: " + frameSize);
        }
        registerSlots = Map.copyOf(registerSlots);
        allocaSlots = Map.copyOf(allocaSlots);
    }

    public static FrameInfo unknown() {
        return new FrameInfo(-1, -1, -1, Map.of(), Map.of());
    }

    public boolean known() {
        return frameSize >= 0;
    }

    // 仅供外部汇编解析使用；生产后端直接携带完整 FrameInfo。
    public static FrameInfo infer(List<MipsBasicBlock> blocks) {
        int frameSize = -1;
        int savedFp = -1;
        int savedRa = -1;
        boolean hasPrologue = false;
        Map<Reg, Integer> constants = new HashMap<>();
        for (MipsBasicBlock block : blocks) {
            for (MipsInstruction instruction : block.instructions()) {
                if (instruction.frameRole() == MipsInstruction.FrameRole.PROLOGUE) {
                    hasPrologue = true;
                }
                if (frameSize < 0 && instruction.opcode() == MipsOpcode.LI) {
                    constants.put(instruction.reg(0), instruction.imm(1).value());
                }
                if (frameSize < 0 && instruction.opcode() == MipsOpcode.ADDIU
                        && instruction.operands().size() == 3
                        && instruction.reg(0).equals(Reg.SP) && instruction.reg(1).equals(Reg.SP)) {
                    frameSize = -instruction.imm(2).value();
                }
                if (frameSize < 0 && instruction.opcode() == MipsOpcode.ADDU
                        && instruction.reg(0).equals(Reg.SP) && instruction.reg(1).equals(Reg.SP)) {
                    Integer immediate = constants.get(instruction.reg(2));
                    if (immediate != null) {
                        frameSize = -immediate;
                    }
                }
                StackSlot slot = instruction.directWordSlot();
                if (slot == null || instruction.operands().isEmpty()) {
                    continue;
                }
                if (instruction.operand(0).equals(Reg.FP)) {
                    savedFp = slot.offset();
                } else if (instruction.operand(0).equals(Reg.RA)) {
                    savedRa = slot.offset();
                }
            }
        }
        if (frameSize < 0 && hasPrologue) {
            frameSize = 0;
        }
        return new FrameInfo(frameSize, savedFp, savedRa, Map.of(), Map.of());
    }

    public StackSlot registerSlot(String name) {
        return registerSlots.get(name);
    }
}
