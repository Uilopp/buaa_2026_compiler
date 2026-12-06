package backend.mips.model;

// 以当前函数帧指针为基准的栈槽身份，不再用汇编字符串充当键。
public record StackSlot(int offset) {
    public MemRef address() {
        return new MemRef(Reg.FP, offset);
    }
}
