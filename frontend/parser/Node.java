package frontend.parser;

import frontend.lexer.Token;

public abstract class Node {
    public abstract Token firstToken();

    public int line() {
        Token first = firstToken();
        return first == null ? 0 : first.line();
    }
}
