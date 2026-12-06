package frontend.semantic;

import frontend.semantic.Type.FuncType;
import frontend.semantic.Type.ValueType;
import frontend.semantic.Type.VarType;

import java.util.List;

public sealed interface Symbol {
    String name();

    int scopeId();

    String typeName();

    record Variable(String name, VarType varType, int scopeId) implements Symbol {
        @Override
        public String typeName() {
            return varType.name();
        }
    }

    record Function(String name, FuncType returnType, List<ValueType> params,
                    int scopeId) implements Symbol {
        public Function {
            params = List.copyOf(params);
        }

        @Override
        public String typeName() {
            return switch (returnType) {
                case VOID -> "VoidFunc";
                case INT -> "IntFunc";
                case CHAR -> "CharFunc";
            };
        }
    }
}
