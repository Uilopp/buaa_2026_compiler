package frontend.semantic;

public final class Type {
    private Type() {
    }

    public enum BaseType { INT, CHAR }

    public enum FuncType { VOID, INT, CHAR }

    public enum ValueType { INT, CHAR, INT_ARRAY, CHAR_ARRAY, VOID }

    public record VarType(BaseType base, boolean isConst, boolean isStatic, boolean isArray) {
        public ValueType valueType() {
            if (base == BaseType.INT) {
                return isArray ? ValueType.INT_ARRAY : ValueType.INT;
            }
            return isArray ? ValueType.CHAR_ARRAY : ValueType.CHAR;
        }

        public String name() {
            StringBuilder sb = new StringBuilder();
            if (isConst) {
                sb.append("Const");
            } else if (isStatic) {
                sb.append("Static");
            }
            sb.append(base == BaseType.INT ? "Int" : "Char");
            if (isArray) {
                sb.append("Array");
            }
            return sb.toString();
        }
    }
}
