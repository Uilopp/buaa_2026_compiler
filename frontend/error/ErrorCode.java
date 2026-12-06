package frontend.error;

public enum ErrorCode {
    ILLEGAL_SYMBOL("a"),
    REDEFINED_NAME("b"),
    UNDEFINED_NAME("c"),
    PARAM_COUNT_MISMATCH("d"),
    TYPE_MISMATCH("e"),
    RETURN_VALUE_IN_VOID_FUNC("f"),
    MISSING_RETURN("g"),
    ASSIGN_TO_CONST("h"),
    MISSING_SEMICOLON("i"),
    MISSING_RPARENT("j"),
    MISSING_RBRACK("k"),
    PRINTF_FORMAT_MISMATCH("l"),
    INVALID_BREAK_CONTINUE("m"),
    DUPLICATE_SWITCH_LABEL("n");

    private final String code;

    ErrorCode(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }
}
