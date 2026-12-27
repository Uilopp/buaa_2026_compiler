package opt;

public interface OptPass<M, C extends PassContext> {
    String name();

    // Pass 不原地修改 input；没有变化时必须返回 input 本身。
    M run(M input, C context);
}
