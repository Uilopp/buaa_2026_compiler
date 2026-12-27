package opt;

// PassManager 的生命周期扩展点，可用于编译统计、调试或迁移分析结果。
@FunctionalInterface
public interface PassObserver<M, C extends PassContext> {
    void afterPass(OptPass<M, C> pass, M before, M after, C context);
}
