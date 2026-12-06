package frontend.semantic;

import frontend.error.CompileError;
import frontend.parser.NonTerminalNode;
import frontend.semantic.ConstantEvaluator.Constant;
import frontend.semantic.Type.ValueType;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public record SemanticResult(
        List<CompileError> errors,
        List<Symbol> symbols,
        Map<NonTerminalNode, ValueType> expressionTypes,
        Map<NonTerminalNode, Symbol.Variable> variableReferences,
        Map<NonTerminalNode, Symbol.Function> callTargets,
        Map<NonTerminalNode, Symbol> declarations,
        Map<Symbol.Variable, List<Constant>> constantValues
) {
    public SemanticResult {
        errors = List.copyOf(errors);
        symbols = List.copyOf(symbols);
        expressionTypes = identityCopy(expressionTypes);
        variableReferences = identityCopy(variableReferences);
        callTargets = identityCopy(callTargets);
        declarations = identityCopy(declarations);
        Map<Symbol.Variable, List<Constant>> constantCopy = new IdentityHashMap<>();
        constantValues.forEach((symbol, values) -> constantCopy.put(symbol, List.copyOf(values)));
        constantValues = Collections.unmodifiableMap(constantCopy);
    }

    public boolean success() {
        return errors.isEmpty();
    }

    public ValueType typeOf(NonTerminalNode node) {
        return expressionTypes.get(node);
    }

    public Symbol.Variable variableOf(NonTerminalNode lval) {
        return variableReferences.get(lval);
    }

    public Symbol.Function callTargetOf(NonTerminalNode call) {
        return callTargets.get(call);
    }

    public Symbol declarationOf(NonTerminalNode definition) {
        return declarations.get(definition);
    }

    public List<Constant> constantValuesOf(Symbol.Variable symbol) {
        return constantValues.get(symbol);
    }

    private static <K, V> Map<K, V> identityCopy(Map<K, V> source) {
        return Collections.unmodifiableMap(new IdentityHashMap<>(source));
    }
}
