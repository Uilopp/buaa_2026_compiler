package ir.model;

// icmp 谓词；text() 输出 LLVM 文本
public enum ComparePredicate {
    EQ("eq"), NE("ne"), SLT("slt"), SGT("sgt"), SLE("sle"), SGE("sge"),
    ULT("ult"), UGT("ugt"), ULE("ule"), UGE("uge");

    private final String text;

    ComparePredicate(String text) {
        this.text = text;
    }

    public String text() {
        return text;
    }
}
