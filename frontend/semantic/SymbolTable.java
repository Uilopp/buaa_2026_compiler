package frontend.semantic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

public class SymbolTable {
    private record Scope(int id, LinkedHashMap<String, Symbol> symbols) {
    }

    private final List<Scope> scopes = new ArrayList<>();
    private int nextScopeId = 0;

    public void enterScope() {
        scopes.add(new Scope(++nextScopeId, new LinkedHashMap<>()));
    }

    public void exitScope() {
        scopes.remove(scopes.size() - 1);
    }

    public int currentScopeId() {
        return scopes.get(scopes.size() - 1).id();
    }

    // 重定义时返回 null
    public Symbol define(Symbol symbol) {
        Scope current = scopes.get(scopes.size() - 1);
        if (current.symbols().containsKey(symbol.name())) {
            return null;
        }
        current.symbols().put(symbol.name(), symbol);
        return symbol;
    }

    // 从内层作用域向外层查找
    public Symbol lookup(String name) {
        for (int i = scopes.size() - 1; i >= 0; i--) {
            Symbol symbol = scopes.get(i).symbols().get(name);
            if (symbol != null) {
                return symbol;
            }
        }
        return null;
    }
}
