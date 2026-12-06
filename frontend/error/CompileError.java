package frontend.error;

public record CompileError(int line, ErrorCode code) {
    public String format() {
        return line + " " + code.code();
    }
}
