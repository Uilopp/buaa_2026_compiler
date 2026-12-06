package frontend.semantic;

import frontend.lexer.Token;
import frontend.parser.Node;
import frontend.parser.NonTerminalNode;
import frontend.parser.NonTerminalType;
import frontend.parser.TerminalNode;
import frontend.semantic.Type.ValueType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static frontend.lexer.TokenType.*;
import static frontend.parser.NonTerminalType.B_TYPE;

// 按语义符号查找常量，不再复制一套按名字管理的作用域
public final class ConstantEvaluator {
    public record Constant(ValueType type, int value) {
    }

    private final Map<Symbol.Variable, List<Constant>> constants;
    private final Function<NonTerminalNode, Symbol.Variable> resolver;

    public ConstantEvaluator(Map<Symbol.Variable, List<Constant>> constants,
                             Function<NonTerminalNode, Symbol.Variable> resolver) {
        this.constants = constants;
        this.resolver = resolver;
    }

    public Constant evaluate(NonTerminalNode node) {
        return switch (node.type()) {
            case EXP, CONST_EXP -> evaluate(singleChild(node));
            case ADD_EXP, MUL_EXP -> evaluateBinary(node);
            case UNARY_EXP -> evaluateUnary(node);
            case PRIMARY_EXP -> evaluatePrimary(node);
            case L_VAL -> evaluateLValue(node);
            case NUMBER -> evaluateNumber(node.firstToken());
            default -> throw unsupported(node);
        };
    }

    public List<Constant> evaluateInitializer(NonTerminalNode initializer, ValueType elementType,
                                               int length, boolean array) {
        List<Constant> values = new ArrayList<>();
        for (int i = 0; i < length; i++) {
            values.add(new Constant(elementType, 0));
        }
        if (initializer == null) {
            return values;
        }
        if (initializer.token(STRCON) != null) {
            List<Integer> bytes = stringBytes(initializer.token(STRCON).lexeme());
            if (!array) {
                values.set(0, new Constant(elementType, bytes.isEmpty() ? 0 : bytes.get(0)));
            } else {
                for (int i = 0; i < Math.min(length, bytes.size()); i++) {
                    values.set(i, new Constant(elementType, bytes.get(i)));
                }
            }
            return values;
        }
        List<NonTerminalNode> expressions = initializer.children(NonTerminalType.CONST_EXP);
        if (expressions.isEmpty()) {
            expressions = initializer.children(NonTerminalType.EXP);
        }
        if (!array && expressions.size() == 1) {
            values.set(0, evaluate(expressions.get(0)));
            return values;
        }
        for (int i = 0; i < Math.min(length, expressions.size()); i++) {
            values.set(i, evaluate(expressions.get(i)));
        }
        return values;
    }

    private Constant evaluateBinary(NonTerminalNode node) {
        List<Node> children = node.children();
        if (children.size() == 1) {
            return evaluate((NonTerminalNode) children.get(0));
        }
        Constant left = evaluate((NonTerminalNode) children.get(0));
        Token operator = ((TerminalNode) children.get(1)).token();
        Constant right = evaluate((NonTerminalNode) children.get(2));
        if (left.type() != right.type() || !isScalar(left.type())) {
            throw new IllegalArgumentException("常量表达式两侧类型不一致");
        }
        int value = switch (operator.type()) {
            case PLUS -> left.value() + right.value();
            case MINU -> left.value() - right.value();
            case MULT -> left.value() * right.value();
            case DIV -> divide(left.value(), right.value());
            case MOD -> left.value() % right.value();
            default -> throw new IllegalArgumentException("不支持的常量运算符 " + operator.lexeme());
        };
        return normalize(left.type(), value);
    }

    private Constant evaluateUnary(NonTerminalNode node) {
        List<Node> children = node.children();
        if (children.size() >= 4 && node.token(LPARENT) != null
                && children.get(1) instanceof NonTerminalNode targetType
                && targetType.type() == B_TYPE) {
            Constant operand = evaluate((NonTerminalNode) children.get(3));
            ValueType target = targetType.firstToken().type() == INTTK
                    ? ValueType.INT : ValueType.CHAR;
            return normalize(target, operand.value());
        }
        if (children.get(0) instanceof NonTerminalNode) {
            NonTerminalNode first = (NonTerminalNode) children.get(0);
            if (first.type() == NonTerminalType.UNARY_OP) {
                Constant operand = evaluate((NonTerminalNode) children.get(1));
                return switch (first.firstToken().type()) {
                    case PLUS -> normalize(operand.type(), operand.value());
                    case MINU -> normalize(operand.type(), -operand.value());
                    case NOT -> new Constant(ValueType.INT, operand.value() == 0 ? 1 : 0);
                    default -> throw unsupported(node);
                };
            }
        }
        return evaluate((NonTerminalNode) children.get(0));
    }

    private Constant evaluatePrimary(NonTerminalNode node) {
        List<Node> children = node.children();
        if (node.token(LPARENT) != null) {
            return evaluate((NonTerminalNode) children.get(1));
        }
        return evaluate((NonTerminalNode) children.get(0));
    }

    private Constant evaluateLValue(NonTerminalNode node) {
        String name = node.token(IDENFR).lexeme();
        Symbol.Variable symbol = resolver.apply(node);
        List<Constant> values = symbol == null ? null : constants.get(symbol);
        if (values == null) {
            throw new IllegalArgumentException("常量表达式中引用了非常量或未定义变量 " + name);
        }
        if (node.token(LBRACK) == null) {
            if (values.size() != 1) {
                throw new IllegalArgumentException("常量数组必须提供下标 " + name);
            }
            return values.get(0);
        }
        Constant index = evaluate(node.children(NonTerminalType.EXP).get(0));
        if (index.type() != ValueType.INT || index.value() < 0 || index.value() >= values.size()) {
            throw new IllegalArgumentException("常量数组下标越界 " + name);
        }
        return values.get(index.value());
    }

    private Constant evaluateNumber(Token token) {
        if (token.type() == INTCON) {
            return new Constant(ValueType.INT, Integer.parseInt(token.lexeme()));
        }
        return new Constant(ValueType.CHAR, decodeChar(token.lexeme()));
    }

    private int divide(int left, int right) {
        if (right == 0) {
            throw new IllegalArgumentException("常量表达式除数为 0");
        }
        return left / right;
    }

    private Constant normalize(ValueType type, int value) {
        return new Constant(type, type == ValueType.CHAR ? value & 0xff : value);
    }

    private boolean isScalar(ValueType type) {
        return type == ValueType.INT || type == ValueType.CHAR;
    }

    private NonTerminalNode singleChild(NonTerminalNode node) {
        return (NonTerminalNode) node.children().get(0);
    }

    private List<Integer> stringBytes(String lexeme) {
        String value = lexeme.substring(1, lexeme.length() - 1);
        List<Integer> bytes = new ArrayList<>();
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == '\\' && i + 1 < value.length() && value.charAt(i + 1) == 'n') {
                bytes.add((int) '\n');
                i++;
            } else {
                bytes.add((int) value.charAt(i));
            }
        }
        return bytes;
    }

    private char decodeChar(String lexeme) {
        String inner = lexeme.substring(1, lexeme.length() - 1);
        if (inner.length() == 1) {
            return inner.charAt(0);
        }
        return switch (inner.charAt(1)) {
            case 'n' -> '\n';
            case 't' -> '\t';
            case 'r' -> '\r';
            case '0' -> '\0';
            case '\\' -> '\\';
            case '\'' -> '\'';
            default -> inner.charAt(1);
        };
    }

    private UnsupportedOperationException unsupported(NonTerminalNode node) {
        return new UnsupportedOperationException(
                "暂不支持常量表达式中的 " + node.type().getGrammarName());
    }
}
