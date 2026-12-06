package frontend.lexer;

import frontend.error.CompileError;
import frontend.error.ErrorCode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.lang.Character.isDigit;
import static java.lang.Character.isLetter;

public class Lexer {
    private record LexResult(Token token, CompileError error) {
    }

    private final String src;
    private int pos = 0;
    private int line = 1;

    private final ArrayDeque<Token> lookahead = new ArrayDeque<>();
    private boolean eof = false;
    private final ArrayList<CompileError> errors = new ArrayList<>();

    private static final Map<String, TokenType> KEYWORDS = new HashMap<>();
    static {
        KEYWORDS.put("int", TokenType.INTTK);
        KEYWORDS.put("char", TokenType.CHARTK);
        KEYWORDS.put("void", TokenType.VOIDTK);
        KEYWORDS.put("main", TokenType.MAINTK);
        KEYWORDS.put("if", TokenType.IFTK);
        KEYWORDS.put("else", TokenType.ELSETK);
        KEYWORDS.put("while", TokenType.WHILETK);
        KEYWORDS.put("return", TokenType.RETURNTK);
        KEYWORDS.put("break", TokenType.BREAKTK);
        KEYWORDS.put("continue", TokenType.CONTINUETK);
        KEYWORDS.put("const", TokenType.CONSTTK);
        KEYWORDS.put("static", TokenType.STATICTK);
        KEYWORDS.put("printf", TokenType.PRINTFTK);
        KEYWORDS.put("switch", TokenType.SWITCHTK);
        KEYWORDS.put("case", TokenType.CASETK);
        KEYWORDS.put("default", TokenType.DEFAULTTK);
    }

    public Lexer(String src) {
        this.src = src;
    }

    public Token peek() {
        return peek(0);
    }

    // offset 为 0 时表示当前 token
    public Token peek(int offset) {
        while (lookahead.size() <= offset && !eof) {
            Token token = readToken();
            if (token == null) {
                eof = true;
            } else {
                lookahead.addLast(token);
            }
        }
        if (lookahead.size() <= offset) {
            return null;
        }
        int index = 0;
        for (Token token : lookahead) {
            if (index++ == offset) {
                return token;
            }
        }
        return null;
    }

    public Token next() {
        peek();
        return lookahead.pollFirst();
    }

    private Token readToken() {
        while (pos < src.length()) {
            skipIgnored();
            if (pos >= src.length()) {
                break;
            }

            char c = src.charAt(pos);
            LexResult result;

            if (isLetter(c) || c == '_') {
                result = readWord();
            } else if (isDigit(c)) {
                result = readIntConst();
            } else if (c == '\'') {
                result = readCharConst();
            } else if (c == '"') {
                result = readStringConst();
            } else {
                result = readOperator();
            }

            if (result.error() != null) {
                errors.add(result.error());
            }
            if (result.token() != null) {
                return result.token();
            }
        }
        return null;
    }

    public List<CompileError> getErrors() {
        return List.copyOf(errors);
    }

    private void skipIgnored() {
        while (pos < src.length()) {
            skipWhitespace();
            if (pos + 1 >= src.length() || src.charAt(pos) != '/') {
                return;
            }
            char next = src.charAt(pos + 1);
            if (next == '/') {
                pos += 2;
                while (pos < src.length() && src.charAt(pos) != '\n') {
                    pos++;
                }
            } else if (next == '*') {
                pos += 2;
                while (pos < src.length()) {
                    if (pos + 1 < src.length()
                            && src.charAt(pos) == '*' && src.charAt(pos + 1) == '/') {
                        pos += 2;
                        break;
                    }
                    if (src.charAt(pos) == '\n') {
                        line++;
                    }
                    pos++;
                }
            } else {
                return;
            }
        }
    }

    private void skipWhitespace() {
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\f') {
                pos++;
            } else if (c == '\n') {
                pos++;
                line++;
            } else {
                return;
            }
        }
    }

    private LexResult readWord() {
        int start = pos;
        int tokenLine = line;

        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (isLetter(c) || isDigit(c) || c == '_') {
                pos++;
            } else {
                break;
            }
        }

        String word = src.substring(start, pos);
        TokenType keyword = KEYWORDS.get(word);
        TokenType type = keyword == null ? TokenType.IDENFR : keyword;
        return new LexResult(new Token(type, word, tokenLine), null);
    }

    private LexResult readIntConst() {
        int start = pos;
        int tokenLine = line;

        while (pos < src.length() && isDigit(src.charAt(pos))) {
            pos++;
        }

        return new LexResult(
                new Token(TokenType.INTCON, src.substring(start, pos), tokenLine), null);
    }

    private LexResult readCharConst() {
        int start = pos;
        int tokenLine = line;

        pos++;
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == '\\' && pos + 1 < src.length()) {
                pos += 2;
            } else if (c == '\'') {
                pos++;
                break;
            } else {
                pos++;
            }
        }

        return new LexResult(
                new Token(TokenType.CHARCON, src.substring(start, pos), tokenLine), null);
    }

    private LexResult readStringConst() {
        int start = pos;
        int tokenLine = line;

        pos++;
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == '\\' && pos + 1 < src.length()) {
                pos += 2;
            } else if (c == '"') {
                pos++;
                break;
            } else {
                pos++;
            }
        }

        return new LexResult(
                new Token(TokenType.STRCON, src.substring(start, pos), tokenLine), null);
    }

    private LexResult readOperator() {
        int tokenLine = line;
        char c = src.charAt(pos);

        if (pos + 1 < src.length()) {
            char next = src.charAt(pos + 1);
            TokenType two = null;
            if (c == '=' && next == '=') two = TokenType.EQL;
            else if (c == '!' && next == '=') two = TokenType.NEQ;
            else if (c == '<' && next == '=') two = TokenType.LEQ;
            else if (c == '>' && next == '=') two = TokenType.GEQ;
            else if (c == '&' && next == '&') two = TokenType.AND;
            else if (c == '|' && next == '|') two = TokenType.OR;

            if (two != null) {
                Token token = new Token(two, src.substring(pos, pos + 2), tokenLine);
                pos += 2;
                return new LexResult(token, null);
            }
        }

        TokenType one = switch (c) {
            case '+' -> TokenType.PLUS;
            case '-' -> TokenType.MINU;
            case '*' -> TokenType.MULT;
            case '/' -> TokenType.DIV;
            case '%' -> TokenType.MOD;
            case '<' -> TokenType.LSS;
            case '>' -> TokenType.GRE;
            case '=' -> TokenType.ASSIGN;
            case '!' -> TokenType.NOT;
            case ',' -> TokenType.COMMA;
            case ';' -> TokenType.SEMICN;
            case '(' -> TokenType.LPARENT;
            case ')' -> TokenType.RPARENT;
            case '[' -> TokenType.LBRACK;
            case ']' -> TokenType.RBRACK;
            case '{' -> TokenType.LBRACE;
            case '}' -> TokenType.RBRACE;
            case ':' -> TokenType.COLON;
            default -> null;
        };

        if (one != null) {
            Token token = new Token(one, String.valueOf(c), tokenLine);
            pos++;
            return new LexResult(token, null);
        }

        pos++;
        if (c == '&' || c == '|') {
            TokenType type = c == '&' ? TokenType.AND : TokenType.OR;
            return new LexResult(new Token(type, String.valueOf(c), tokenLine),
                    new CompileError(tokenLine, ErrorCode.ILLEGAL_SYMBOL));
        }
        return new LexResult(null, new CompileError(tokenLine, ErrorCode.ILLEGAL_SYMBOL));
    }
}
