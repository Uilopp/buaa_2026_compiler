package opt;

// 编译配置：开关值见 OptFlag，此处只保留总开关与不动点预算
public final class OptConfig {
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

    // 总开关：关闭后禁用下面所有优化
    public static final boolean ENABLE_OPTIMIZATION = true;

    // 不动点优化预算；达到上限时保留最近一次合法 IR
    // ponytail: 2/1 是性价比拐点——收敛通常 2 轮内完成，再多只是白算的结算轮。
    public static final int IR_PROPAGATE_MAX_ROUNDS = 2;
    public static final int IR_GVN_MAX_ROUNDS = 2;

    public boolean enabled(OptFlag flag) {
        return ENABLE_OPTIMIZATION && flag.enabled();
    }
}
