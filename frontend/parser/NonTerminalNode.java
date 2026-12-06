package frontend.parser;

import frontend.lexer.Token;
import frontend.lexer.TokenType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class NonTerminalNode extends Node {
    private final NonTerminalType type;
    private final List<Node> children = new ArrayList<>();

    public NonTerminalNode(NonTerminalType type) {
        this.type = type;
    }

    public NonTerminalType type() {
        return type;
    }

    public List<Node> children() {
        return Collections.unmodifiableList(children);
    }

    public void addChild(Node child) {
        children.add(child);
    }

    public List<NonTerminalNode> children(NonTerminalType type) {
        List<NonTerminalNode> result = new ArrayList<>();
        for (Node child : children) {
            if (child instanceof NonTerminalNode node && node.type == type) {
                result.add(node);
            }
        }
        return result;
    }

    public Token token(TokenType type) {
        for (Node child : children) {
            if (child instanceof TerminalNode node && node.token().type() == type) {
                return node.token();
            }
        }
        return null;
    }

    @Override
    public Token firstToken() {
        for (Node child : children) {
            Token first = child.firstToken();
            if (first != null) {
                return first;
            }
        }
        return null;
    }
}
