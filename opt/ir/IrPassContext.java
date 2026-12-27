package opt.ir;

import opt.OptConfig;
import opt.PassContext;
import opt.ir.support.IrAnalysisManager;

import java.util.Objects;

// IR 管线独占分析缓存；缓存按函数/模块对象身份索引，变换产生新对象后自然失效。
public final class IrPassContext implements PassContext {
    private final OptConfig config;
    private final IrAnalysisManager analyses = new IrAnalysisManager();

    public IrPassContext(OptConfig config) {
        this.config = Objects.requireNonNull(config);
    }

    @Override
    public OptConfig config() {
        return config;
    }

    public IrAnalysisManager analyses() {
        return analyses;
    }
}
