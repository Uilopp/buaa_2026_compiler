package opt;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

// 通用执行器只负责顺序执行、生命周期通知和校验，不认识具体模块或分析缓存。
public final class PassManager<M, C extends PassContext> {
    private final List<OptPass<M, C>> passes = new ArrayList<>();
    private final Consumer<M> verifier;
    private final PassObserver<M, C> observer;

    public PassManager(Consumer<M> verifier) {
        this(verifier, (pass, before, after, context) -> { });
    }

    public PassManager(Consumer<M> verifier, PassObserver<M, C> observer) {
        this.verifier = Objects.requireNonNull(verifier);
        this.observer = Objects.requireNonNull(observer);
    }

    public PassManager<M, C> add(OptPass<M, C> pass) {
        passes.add(Objects.requireNonNull(pass));
        return this;
    }

    public boolean isEmpty() {
        return passes.isEmpty();
    }

    public M run(M input, C context) {
        M current = input;
        for (OptPass<M, C> pass : passes) {
            M next = Objects.requireNonNull(pass.run(current, context),
                    () -> "Pass [" + pass.name() + "] 返回了 null");
            observer.afterPass(pass, current, next, context);
            current = next;
            if (context.config().verify()) {
                verify(pass, current);
            }
        }
        return current;
    }

    private void verify(OptPass<M, C> pass, M module) {
        try {
            verifier.accept(module);
        } catch (IllegalStateException error) {
            throw new IllegalStateException("Pass [" + pass.name() + "] 后 " + error.getMessage(), error);
        }
    }
}
