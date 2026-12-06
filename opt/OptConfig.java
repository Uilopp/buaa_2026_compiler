package opt;

import opt.ir.support.AnalysisManager;

// 集中管理优化开关：修改这里的布尔值后重新编译即可生效
public final class OptConfig {
    private final AnalysisManager analyses = new AnalysisManager();
    private final boolean verify;

    public OptConfig() {
        this(false);
    }

    public OptConfig(boolean verify) {
        this.verify = verify;
    }

    public boolean verify() {
        return verify;
    }

    public AnalysisManager analyses() {
        return analyses;
    }

    // 总开关：关闭后禁用下面所有优化
    public static final boolean ENABLE_OPTIMIZATION = true;

    // 不动点优化预算；达到上限时保留最近一次合法 IR
    public static final int IR_PROPAGATE_MAX_ROUNDS = 8;
    public static final int IR_GVN_MAX_ROUNDS = 4;

    // IR 优化
    public static final boolean IR_CONSTANT_FOLDING = true;
    public static final boolean IR_INST_COMBINE = true;
    public static final boolean IR_COPY_PROPAGATION = true;
    public static final boolean IR_FUNCTION_SPECIALIZATION = false;
    public static final boolean IR_FUNCTION_INLINING = true;
    public static final boolean IR_TAIL_CALL = true;
    public static final boolean IR_UNUSED_FUNCTION_ELIMINATION = true;
    public static final boolean IR_MEM2REG = true;
    public static final boolean IR_GVN = true;
    public static final boolean IR_PURE_CALL_OPTIMIZATION = true;
    public static final boolean IR_GCM = false;
    public static final boolean IR_LICM = true;
    public static final boolean IR_SIMPLIFY_CFG = false;
    public static final boolean IR_LOCAL_MEMORY_OPTIMIZATION = true;
    public static final boolean IR_GLOBAL_MEMORY_OPTIMIZATION = true;
    public static final boolean IR_STRENGTH_REDUCTION = true;
    public static final boolean IR_GENERAL_CONSTANT_DIVISION = false;
    public static final boolean IR_LOCAL_CSE = true;
    public static final boolean IR_UNREACHABLE_BLOCK_ELIMINATION = true;
    public static final boolean IR_DEAD_CODE_ELIMINATION = true;

    // MIPS 优化
    public static final boolean MIPS_LOOP_ROTATION = true;
    public static final boolean MIPS_LOOP_UNROLL = false;
    public static final boolean MIPS_PEEPHOLE = true;
    public static final boolean MIPS_REGISTER_CACHE = true;
    public static final boolean MIPS_MOVE_PROPAGATION = true;
    public static final boolean MIPS_DEAD_STORE_ELIMINATION = true;
    public static final boolean MIPS_GLOBAL_REGISTER_ALLOCATION = true;
    public static final boolean MIPS_GRAPH_COLORING = true;

    public boolean enabled(OptFlag flag) {
        if (!ENABLE_OPTIMIZATION) {
            return false;
        }
        return switch (flag) {
            case IR_CONSTANT_FOLDING -> IR_CONSTANT_FOLDING;
            case IR_INST_COMBINE -> IR_INST_COMBINE;
            case IR_COPY_PROPAGATION -> IR_COPY_PROPAGATION;
            case IR_FUNCTION_SPECIALIZATION -> IR_FUNCTION_SPECIALIZATION;
            case IR_FUNCTION_INLINING -> IR_FUNCTION_INLINING;
            case IR_TAIL_CALL -> IR_TAIL_CALL;
            case IR_UNUSED_FUNCTION_ELIMINATION -> IR_UNUSED_FUNCTION_ELIMINATION;
            case IR_MEM2REG -> IR_MEM2REG;
            case IR_GVN -> IR_GVN;
            case IR_PURE_CALL_OPTIMIZATION -> IR_PURE_CALL_OPTIMIZATION;
            case IR_GCM -> IR_GCM;
            case IR_LICM -> IR_LICM;
            case IR_SIMPLIFY_CFG -> IR_SIMPLIFY_CFG;
            case IR_LOCAL_MEMORY_OPTIMIZATION -> IR_LOCAL_MEMORY_OPTIMIZATION;
            case IR_GLOBAL_MEMORY_OPTIMIZATION -> IR_GLOBAL_MEMORY_OPTIMIZATION;
            case IR_STRENGTH_REDUCTION -> IR_STRENGTH_REDUCTION;
            case IR_GENERAL_CONSTANT_DIVISION -> IR_GENERAL_CONSTANT_DIVISION;
            case IR_LOCAL_CSE -> IR_LOCAL_CSE;
            case IR_UNREACHABLE_BLOCK_ELIMINATION -> IR_UNREACHABLE_BLOCK_ELIMINATION;
            case IR_DEAD_CODE_ELIMINATION -> IR_DEAD_CODE_ELIMINATION;
            case MIPS_LOOP_ROTATION -> MIPS_LOOP_ROTATION;
            case MIPS_LOOP_UNROLL -> MIPS_LOOP_UNROLL;
            case MIPS_PEEPHOLE -> MIPS_PEEPHOLE;
            case MIPS_REGISTER_CACHE -> MIPS_REGISTER_CACHE;
            case MIPS_MOVE_PROPAGATION -> MIPS_MOVE_PROPAGATION;
            case MIPS_DEAD_STORE_ELIMINATION -> MIPS_DEAD_STORE_ELIMINATION;
            case MIPS_GLOBAL_REGISTER_ALLOCATION -> MIPS_GLOBAL_REGISTER_ALLOCATION;
            case MIPS_GRAPH_COLORING -> MIPS_GRAPH_COLORING;
        };
    }
}
