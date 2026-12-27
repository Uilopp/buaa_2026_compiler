package opt;

// 优化开关的唯一真源：改这里的布尔值后重新编译即生效，勿再另抄字段
public enum OptFlag {
    IR_CONSTANT_FOLDING(true),
    IR_INST_COMBINE(true),
    IR_COPY_PROPAGATION(true),
    IR_FUNCTION_INLINING(true),
    IR_MEM2REG(true),
    IR_GVN(true),
    IR_PURE_CALL_OPTIMIZATION(true),
    IR_LICM(true),
    IR_STRENGTH_REDUCTION(true),
    IR_DEAD_CODE_ELIMINATION(true),
    MIPS_PEEPHOLE(true),
    MIPS_DEAD_STORE_ELIMINATION(true),
    MIPS_LOOP_ROTATION(true),
    MIPS_LOOP_CONSTANT_HOISTING(true),
    MIPS_COUNTED_LOOP_BRANCH(true),
    MIPS_LOOP_UNROLLING(true);

    private final boolean enabled;

    OptFlag(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }
}
