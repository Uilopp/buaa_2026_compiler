package frontend.parser;

import frontend.lexer.Token;

public final class TerminalNode extends Node {
    private final Token token;

    public TerminalNode(Token token) {
        this.token = token;
    }

    public Token token() {
        return token;
    }

    @Override
    public Token firstToken() {
        return token;
    }
}
