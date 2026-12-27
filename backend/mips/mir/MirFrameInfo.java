package backend.mips.mir;

import backend.mips.model.StackSlot;

import java.util.Map;

// 分配前已经确定的局部对象和 ABI 区域；溢出槽与保存寄存器槽由分配器追加。
public record MirFrameInfo(int baseFrameSize, int savedFpOffset, int savedRaOffset,
                           Map<String, StackSlot> allocaSlots) {
    public MirFrameInfo {
        allocaSlots = Map.copyOf(allocaSlots);
    }
}
