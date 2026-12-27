package ir.model;

// 类型转换指令；text() 输出 LLVM 文本
public enum CastOpcode {
    ZEXT("zext"), TRUNC("trunc"), BITCAST("bitcast");

    private final String text;

    CastOpcode(String text) {
        this.text = text;
    }

    public String text() {
        return text;
    }
}
