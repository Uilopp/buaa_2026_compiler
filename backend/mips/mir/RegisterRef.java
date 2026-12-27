package backend.mips.mir;

import backend.mips.model.Reg;

// 虚拟寄存器只在 MIR 中存在；Reg 表示 ABI 固定位置或分配器最终选定的物理寄存器。
public non-sealed interface RegisterRef extends MirOperand {
    String name();

    String format();
}
