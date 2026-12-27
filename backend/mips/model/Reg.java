package backend.mips.model;

import backend.mips.mir.RegisterRef;
import java.util.Objects;

public record Reg(String name) implements MipsOperand, RegisterRef {
    public static final Reg ZERO = new Reg("$zero");
    public static final Reg V0 = new Reg("$v0");
    public static final Reg V1 = new Reg("$v1");
    public static final Reg A0 = new Reg("$a0");
    public static final Reg A1 = new Reg("$a1");
    public static final Reg A2 = new Reg("$a2");
    public static final Reg A3 = new Reg("$a3");
    public static final Reg T0 = new Reg("$t0");
    public static final Reg T1 = new Reg("$t1");
    public static final Reg T2 = new Reg("$t2");
    public static final Reg T3 = new Reg("$t3");
    public static final Reg T4 = new Reg("$t4");
    public static final Reg T5 = new Reg("$t5");
    public static final Reg T6 = new Reg("$t6");
    public static final Reg T7 = new Reg("$t7");
    public static final Reg T8 = new Reg("$t8");
    public static final Reg T9 = new Reg("$t9");
    // 操作系统保留寄存器，不参与分配；最终代码可在不跨调用的区域作临时寄存器。
    public static final Reg K0 = new Reg("$k0");
    public static final Reg K1 = new Reg("$k1");
    public static final Reg S0 = new Reg("$s0");
    public static final Reg S1 = new Reg("$s1");
    public static final Reg S2 = new Reg("$s2");
    public static final Reg S3 = new Reg("$s3");
    public static final Reg S4 = new Reg("$s4");
    public static final Reg S5 = new Reg("$s5");
    public static final Reg S6 = new Reg("$s6");
    public static final Reg S7 = new Reg("$s7");
    public static final Reg SP = new Reg("$sp");
    public static final Reg FP = new Reg("$fp");
    public static final Reg RA = new Reg("$ra");
    public static final Reg HI = new Reg("$hi");
    public static final Reg LO = new Reg("$lo");

    public Reg {
        Objects.requireNonNull(name);
        if (!name.startsWith("$") || name.length() < 2) {
            throw new IllegalArgumentException("非法 MIPS 寄存器: " + name);
        }
    }

    @Override
    public String format() {
        return name;
    }

    @Override
    public String toString() {
        return name;
    }
}
