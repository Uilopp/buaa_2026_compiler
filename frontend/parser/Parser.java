package frontend.parser;

import frontend.error.CompileError;
import frontend.error.ErrorCode;
import frontend.lexer.Lexer;
import frontend.lexer.Token;
import frontend.lexer.TokenType;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static frontend.error.ErrorCode.*;
import static frontend.lexer.TokenType.*;
import static frontend.parser.NonTerminalType.*;

public class Parser {
    private final Lexer lexer;
    private Node cst;
    private Token lastToken;
    private final List<CompileError> errors = new ArrayList<>();

    public Parser(Lexer lexer) {
        this.lexer = lexer;
    }

    public Node getCst() {
        return cst;
    }

    public List<CompileError> getErrors() {
        return List.copyOf(errors);
    }

    public Node parse() {
        cst = parseCompUnit();
        return cst;
    }

    // 编译单元
    // CompUnit -> {Decl} {FuncDef} MainFuncDef
    private NonTerminalNode parseCompUnit() {
        NonTerminalNode node = new NonTerminalNode(COMP_UNIT);
        // int char 开头时 要多看两个 token
        while (type() == CONSTTK || type() == STATICTK
                || ((type() == INTTK || type() == CHARTK)
                && type(1) != MAINTK && type(2) != LPARENT)) {
            node.addChild(parseDecl());
        }
        while (type() == VOIDTK || ((type() == INTTK || type() == CHARTK)
                && type(1) == IDENFR && type(2) == LPARENT)) {
            node.addChild(parseFuncDef());
        }
        node.addChild(parseMainFuncDef());
        return node;
    }

    // 声明
    // Decl -> ConstDecl | VarDecl
    private NonTerminalNode parseDecl() {
        NonTerminalNode node = new NonTerminalNode(DECL);
        if (FirstSets.starts(FirstSets.CONST_DECL, type())) {
            node.addChild(parseConstDecl());
        } else {
            node.addChild(parseVarDecl());
        }
        return node;
    }

    // ConstDecl -> 'const' BType ConstDef { ',' ConstDef } ';'
    private NonTerminalNode parseConstDecl() {
        NonTerminalNode node = new NonTerminalNode(CONST_DECL);
        node.addChild(takeToken());
        node.addChild(parseBType());
        node.addChild(parseConstDef());
        while (type() == COMMA) {
            node.addChild(takeToken());
            node.addChild(parseConstDef());
        }
        expect(node, SEMICN);
        return node;
    }

    // ConstDef -> Ident ['[' ConstExp ']'] '=' ConstInitVal
    private NonTerminalNode parseConstDef() {
        NonTerminalNode node = new NonTerminalNode(CONST_DEF);
        node.addChild(takeToken());
        if (type() == LBRACK) {
            node.addChild(takeToken());
            node.addChild(parseConstExp());
            expect(node, RBRACK);
        }
        node.addChild(takeToken());
        node.addChild(parseConstInitVal());
        return node;
    }

    // ConstInitVal -> ConstExp | '{' [ConstExp { ',' ConstExp }] '}' | StringConst
    private NonTerminalNode parseConstInitVal() {
        NonTerminalNode node = new NonTerminalNode(CONST_INIT_VAL);
        if (type() == LBRACE) {
            node.addChild(takeToken());
            if (type() != RBRACE) {
                node.addChild(parseConstExp());
                while (type() == COMMA) {
                    node.addChild(takeToken());
                    node.addChild(parseConstExp());
                }
            }
            node.addChild(takeToken());
        } else if (type() == STRCON) {
            node.addChild(takeToken());
        } else {
            node.addChild(parseConstExp());
        }
        return node;
    }

    // VarDecl -> ['static'] BType VarDef { ',' VarDef } ';'
    private NonTerminalNode parseVarDecl() {
        NonTerminalNode node = new NonTerminalNode(VAR_DECL);
        if (type() == STATICTK) {
            node.addChild(takeToken());
        }
        node.addChild(parseBType());
        node.addChild(parseVarDef());
        while (type() == COMMA) {
            node.addChild(takeToken());
            node.addChild(parseVarDef());
        }
        expect(node, SEMICN);
        return node;
    }

    // VarDef -> Ident ['[' ConstExp ']'] ['=' InitVal]
    private NonTerminalNode parseVarDef() {
        NonTerminalNode node = new NonTerminalNode(VAR_DEF);
        node.addChild(takeToken());
        if (type() == LBRACK) {
            node.addChild(takeToken());
            node.addChild(parseConstExp());
            expect(node, RBRACK);
        }
        if (type() == ASSIGN) {
            node.addChild(takeToken());
            node.addChild(parseInitVal());
        }
        return node;
    }

    // InitVal -> Exp | '{' [Exp { ',' Exp }] '}' | StringConst
    private NonTerminalNode parseInitVal() {
        NonTerminalNode node = new NonTerminalNode(INIT_VAL);
        if (type() == LBRACE) {
            node.addChild(takeToken());
            if (type() != RBRACE) {
                node.addChild(parseExp());
                while (type() == COMMA) {
                    node.addChild(takeToken());
                    node.addChild(parseExp());
                }
            }
            node.addChild(takeToken());
        } else if (type() == STRCON) {
            node.addChild(takeToken());
        } else {
            node.addChild(parseExp());
        }
        return node;
    }

    // 函数
    // FuncDef -> FuncType Ident '(' [FuncFParams] ')' Block
    private NonTerminalNode parseFuncDef() {
        NonTerminalNode node = new NonTerminalNode(FUNC_DEF);
        node.addChild(parseFuncType());
        node.addChild(takeToken());
        node.addChild(takeToken());
        if (FirstSets.starts(FirstSets.FUNC_F_PARAMS, type())) {
            node.addChild(parseFuncFParams());
        }
        expect(node, RPARENT);
        node.addChild(parseBlock());
        return node;
    }

    // MainFuncDef -> 'int' 'main' '(' ')' Block
    private NonTerminalNode parseMainFuncDef() {
        NonTerminalNode node = new NonTerminalNode(MAIN_FUNC_DEF);
        node.addChild(takeToken());
        node.addChild(takeToken());
        node.addChild(takeToken());
        expect(node, RPARENT);
        node.addChild(parseBlock());
        return node;
    }

    // FuncType -> 'void' | 'int' | 'char'
    private NonTerminalNode parseFuncType() {
        NonTerminalNode node = new NonTerminalNode(FUNC_TYPE);
        node.addChild(takeToken());
        return node;
    }

    // FuncFParams -> FuncFParam { ',' FuncFParam }
    private NonTerminalNode parseFuncFParams() {
        NonTerminalNode node = new NonTerminalNode(FUNC_F_PARAMS);
        node.addChild(parseFuncFParam());
        while (type() == COMMA) {
            node.addChild(takeToken());
            node.addChild(parseFuncFParam());
        }
        return node;
    }

    // FuncFParam -> BType Ident ['[' ']']
    private NonTerminalNode parseFuncFParam() {
        NonTerminalNode node = new NonTerminalNode(FUNC_F_PARAM);
        node.addChild(parseBType());
        node.addChild(takeToken());
        if (type() == LBRACK) {
            node.addChild(takeToken());
            expect(node, RBRACK);
        }
        return node;
    }

    // Block -> '{' {BlockItem} '}'
    private NonTerminalNode parseBlock() {
        NonTerminalNode node = new NonTerminalNode(BLOCK);
        node.addChild(takeToken());
        while (type() != RBRACE && type() != null) {
            node.addChild(parseBlockItem());
        }
        node.addChild(takeToken());
        return node;
    }

    // BlockItem -> Decl | Stmt
    private NonTerminalNode parseBlockItem() {
        NonTerminalNode node = new NonTerminalNode(BLOCK_ITEM);
        if (FirstSets.starts(FirstSets.DECL, type())) {
            node.addChild(parseDecl());
        } else {
            node.addChild(parseStmt());
        }
        return node;
    }

    // 语句
    // Stmt -> LVal '=' Exp ';' | [Exp] ';' | Block
    //      | 'if' '(' Cond ')' Stmt ['else' Stmt]
    //      | 'while' '(' Cond ')' Stmt
    //      | 'switch' '(' Exp ')' '{' {CaseStmt} '}'
    //      | 'break' ';' | 'continue' ';'
    //      | 'return' [Exp] ';'
    //      | 'printf' '(' StringConst { ',' Exp } ')' ';'
    private NonTerminalNode parseStmt() {
        NonTerminalNode stmt = new NonTerminalNode(STMT);
        switch (type()) {
            case LBRACE -> {
                stmt.addChild(parseBlock());
                return stmt;
            }
            case IFTK -> {
                stmt.addChild(takeToken());
                stmt.addChild(takeToken());
                stmt.addChild(parseCond());
                expect(stmt, RPARENT);
                stmt.addChild(parseStmt());
                if (type() == ELSETK) {
                    stmt.addChild(takeToken());
                    stmt.addChild(parseStmt());
                }
                return stmt;
            }
            case WHILETK -> {
                stmt.addChild(takeToken());
                stmt.addChild(takeToken());
                stmt.addChild(parseCond());
                expect(stmt, RPARENT);
                stmt.addChild(parseStmt());
                return stmt;
            }
            case SWITCHTK -> {
                stmt.addChild(takeToken());
                stmt.addChild(takeToken());
                stmt.addChild(parseExp());
                expect(stmt, RPARENT);
                stmt.addChild(takeToken());
                while (FirstSets.starts(FirstSets.CASE_STMT, type())) {
                    stmt.addChild(parseCaseStmt());
                }
                stmt.addChild(takeToken());
                return stmt;
            }
            case BREAKTK, CONTINUETK -> {
                stmt.addChild(takeToken());
                expect(stmt, SEMICN);
                return stmt;
            }
            case RETURNTK -> {
                stmt.addChild(takeToken());
                if (FirstSets.starts(FirstSets.EXP, type())) {
                    stmt.addChild(parseExp());
                }
                expect(stmt, SEMICN);
                return stmt;
            }
            case PRINTFTK -> {
                stmt.addChild(takeToken());
                stmt.addChild(takeToken());
                stmt.addChild(takeToken());
                while (type() == COMMA) {
                    stmt.addChild(takeToken());
                    stmt.addChild(parseExp());
                }
                expect(stmt, RPARENT);
                expect(stmt, SEMICN);
                return stmt;
            }
            case SEMICN -> {
                stmt.addChild(takeToken());
                return stmt;
            }
            default -> {
            }
        }

        NonTerminalNode exp = parseExp();
        if (type() == ASSIGN) {
            NonTerminalNode lval = extractAssignmentTarget(exp);
            if (lval != null) {
                // 赋值左边只能是单独的 LVal
                stmt.addChild(lval);
                stmt.addChild(takeToken());
                stmt.addChild(parseExp());
                expect(stmt, SEMICN);
                return stmt;
            }
        }
        stmt.addChild(exp);
        expect(stmt, SEMICN);
        return stmt;
    }

    private NonTerminalNode extractAssignmentTarget(NonTerminalNode exp) {
        NonTerminalNode cursor = exp;
        while (cursor.type() != L_VAL) {
            if (cursor.children().size() != 1
                    || !(cursor.children().get(0) instanceof NonTerminalNode child)) {
                return null;
            }
            cursor = child;
        }
        return cursor;
    }

    // CaseStmt -> 'case' Number ':' {Stmt} | 'default' ':' {Stmt}
    private NonTerminalNode parseCaseStmt() {
        NonTerminalNode node = new NonTerminalNode(CASE_STMT);
        node.addChild(takeToken());
        if (node.token(CASETK) != null) {
            node.addChild(parseNumber());
        }
        node.addChild(takeToken());
        while (!FirstSets.starts(FirstSets.CASE_STMT, type())
                && type() != RBRACE && type() != null) {
            node.addChild(parseStmt());
        }
        return node;
    }

    // 表达式
    // Exp -> AddExp
    private NonTerminalNode parseExp() {
        NonTerminalNode node = new NonTerminalNode(EXP);
        node.addChild(parseAddExp());
        return node;
    }

    // Cond -> LOrExp
    private NonTerminalNode parseCond() {
        NonTerminalNode node = new NonTerminalNode(COND);
        node.addChild(parseLOrExp());
        return node;
    }

    // ConstExp -> AddExp
    private NonTerminalNode parseConstExp() {
        NonTerminalNode node = new NonTerminalNode(CONST_EXP);
        node.addChild(parseAddExp());
        return node;
    }

    // LOrExp -> LAndExp | LOrExp '||' LAndExp
    private NonTerminalNode parseLOrExp() {
        return parseLeftAssoc(L_OR_EXP, Set.of(OR), this::parseLAndExp);
    }

    // LAndExp -> EqExp | LAndExp '&&' EqExp
    private NonTerminalNode parseLAndExp() {
        return parseLeftAssoc(L_AND_EXP, Set.of(AND), this::parseEqExp);
    }

    // EqExp -> RelExp | EqExp ('==' | '!=') RelExp
    private NonTerminalNode parseEqExp() {
        return parseLeftAssoc(EQ_EXP, Set.of(EQL, NEQ), this::parseRelExp);
    }

    // RelExp -> AddExp | RelExp ('<' | '>' | '<=' | '>=') AddExp
    private NonTerminalNode parseRelExp() {
        return parseLeftAssoc(REL_EXP, Set.of(LSS, GRE, LEQ, GEQ), this::parseAddExp);
    }

    // AddExp -> MulExp | AddExp ('+' | '-') MulExp
    private NonTerminalNode parseAddExp() {
        return parseLeftAssoc(ADD_EXP, Set.of(PLUS, MINU), this::parseMulExp);
    }

    // MulExp -> UnaryExp | MulExp ('*' | '/' | '%') UnaryExp
    private NonTerminalNode parseMulExp() {
        return parseLeftAssoc(MUL_EXP, Set.of(MULT, DIV, MOD), this::parseUnaryExp);
    }

    // 左递归改成循环
    private NonTerminalNode parseLeftAssoc(NonTerminalType type, Set<TokenType> operators,
                                           Supplier<NonTerminalNode> operand) {
        NonTerminalNode left = new NonTerminalNode(type);
        left.addChild(operand.get());
        while (type() != null && operators.contains(type())) {
            NonTerminalNode parent = new NonTerminalNode(type);
            parent.addChild(left);
            parent.addChild(takeToken());
            parent.addChild(operand.get());
            left = parent;
        }
        return left;
    }

    // UnaryExp -> PrimaryExp | Ident '(' [FuncRParams] ')'
    //          | UnaryOp UnaryExp | '(' BType ')' UnaryExp
    private NonTerminalNode parseUnaryExp() {
        NonTerminalNode node = new NonTerminalNode(UNARY_EXP);
        if (FirstSets.starts(FirstSets.UNARY_OP, type())) {
            node.addChild(parseUnaryOp());
            node.addChild(parseUnaryExp());
        } else if (type() == LPARENT && FirstSets.starts(FirstSets.B_TYPE, type(1))) {
            // 第二个 token 是类型 说明这是类型转换
            node.addChild(takeToken());
            node.addChild(parseBType());
            expect(node, RPARENT);
            node.addChild(parseUnaryExp());
        } else if (type() == IDENFR && type(1) == LPARENT) {
            // Ident 后面是左括号 说明这是函数调用
            node.addChild(takeToken());
            node.addChild(takeToken());
            if (FirstSets.starts(FirstSets.EXP, type())) {
                node.addChild(parseFuncRParams());
            }
            expect(node, RPARENT);
        } else {
            node.addChild(parsePrimaryExp());
        }
        return node;
    }

    // UnaryOp -> '+' | '-' | '!'
    private NonTerminalNode parseUnaryOp() {
        NonTerminalNode node = new NonTerminalNode(UNARY_OP);
        node.addChild(takeToken());
        return node;
    }

    // BType -> 'int' | 'char'
    private NonTerminalNode parseBType() {
        NonTerminalNode node = new NonTerminalNode(B_TYPE);
        node.addChild(takeToken());
        return node;
    }

    // FuncRParams -> Exp { ',' Exp }
    private NonTerminalNode parseFuncRParams() {
        NonTerminalNode node = new NonTerminalNode(FUNC_R_PARAMS);
        node.addChild(parseExp());
        while (type() == COMMA) {
            node.addChild(takeToken());
            node.addChild(parseExp());
        }
        return node;
    }

    // PrimaryExp -> '(' Exp ')' | LVal | Number
    private NonTerminalNode parsePrimaryExp() {
        NonTerminalNode node = new NonTerminalNode(PRIMARY_EXP);
        if (type() == LPARENT) {
            node.addChild(takeToken());
            node.addChild(parseExp());
            expect(node, RPARENT);
        } else if (type() == IDENFR) {
            node.addChild(parseLVal());
        } else {
            node.addChild(parseNumber());
        }
        return node;
    }

    // LVal -> Ident ['[' Exp ']']
    private NonTerminalNode parseLVal() {
        NonTerminalNode node = new NonTerminalNode(L_VAL);
        node.addChild(takeToken());
        if (type() == LBRACK) {
            node.addChild(takeToken());
            node.addChild(parseExp());
            expect(node, RBRACK);
        }
        return node;
    }

    // Number -> IntConst | CharConst
    private NonTerminalNode parseNumber() {
        NonTerminalNode node = new NonTerminalNode(NUMBER);
        node.addChild(takeToken());
        return node;
    }

    // 词法工具
    private TokenType type() {
        return type(0);
    }

    private TokenType type(int offset) {
        Token token = lexer.peek(offset);
        return token == null ? null : token.type();
    }

    private TerminalNode takeToken() {
        lastToken = lexer.next();
        return new TerminalNode(lastToken);
    }

    // 缺少分号或右括号时 不消费当前 token
    private void expect(NonTerminalNode node, TokenType expected) {
        if (type() == expected) {
            node.addChild(takeToken());
        } else {
            ErrorCode code = switch (expected) {
                case SEMICN -> MISSING_SEMICOLON;
                case RPARENT -> MISSING_RPARENT;
                default -> MISSING_RBRACK;
            };
            errors.add(new CompileError(lastToken.line(), code));
        }
    }

    // CST 输出
    // 后序遍历输出 CST
    public void output(Writer writer) throws IOException {
        outputNode(cst, writer);
    }

    private void outputNode(Node node, Writer writer) throws IOException {
        if (node instanceof TerminalNode terminal) {
            Token token = terminal.token();
            writer.write(token.type().name() + " " + token.lexeme());
        } else if (node instanceof NonTerminalNode nonterminal) {
            for (Node child : nonterminal.children()) {
                outputNode(child, writer);
            }
            NonTerminalType type = nonterminal.type();
            if (type == DECL || type == B_TYPE || type == BLOCK_ITEM) {
                return;
            }
            writer.write("<" + type.getGrammarName() + ">");
        }
        writer.write(System.lineSeparator());
    }
}
