package opt;

import ir.IrVerifier;
import ir.model.IrModule;

import java.util.ArrayList;
import java.util.List;

// 同一类 Pass 按注册顺序执行 后续 Pass 读取前一个 Pass 的结果
public final class PassManager<T> {
    private final List<OptPass<T>> passes = new ArrayList<>();

    public PassManager<T> add(OptPass<T> pass) {
        passes.add(pass);
        return this;
    }

    public boolean isEmpty() {
        return passes.isEmpty();
    }

    public T run(T input, OptConfig config) {
        T result = input;
        for (OptPass<T> pass : passes) {
            result = pass.run(result, config);
            config.analyses().invalidate();
            if (OptConfig.VERIFY_IR && result instanceof IrModule module) {
                try {
                    IrVerifier.verify(module);
                } catch (IllegalStateException error) {
                    throw new IllegalStateException("Pass [" + pass.name() + "] 后 " + error.getMessage(), error);
                }
            }
        }
        return result;
    }
}
