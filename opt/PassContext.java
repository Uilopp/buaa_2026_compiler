package opt;

// 一次优化运行所需的阶段状态；具体阶段可扩展自己的上下文。
public interface PassContext {
    OptConfig config();
}
