package opt;

public interface OptPass<T> {
    String name();

    T run(T input, OptConfig config);
}
