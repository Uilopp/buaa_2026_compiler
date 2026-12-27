package ir.model;

// 二元运算的 LLVM 助记符；text() 输出 LLVM 文本
public enum IrOpcode {
    ADD("add"), SUB("sub"), MUL("mul"),
    SDIV("sdiv"), UDIV("udiv"), SREM("srem"), UREM("urem"),
    SHL("shl"), ASHR("ashr"), LSHR("lshr"), AND("and"), XOR("xor");

    private final String text;

    IrOpcode(String text) {
        this.text = text;
    }

    public String text() {
        return text;
    }
}
