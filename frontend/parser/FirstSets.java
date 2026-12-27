package frontend.parser;

import frontend.lexer.TokenType;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;

import static frontend.lexer.TokenType.*;

public final class FirstSets {
    private record Branch(Set<TokenType> first) {
    }

    private FirstSets() {
    }

    // 底层集合
    public static final Set<TokenType> NUMBER = set(INTCON, CHARCON);
    public static final Set<TokenType> B_TYPE = set(INTTK, CHARTK);
    public static final Set<TokenType> FUNC_TYPE = set(VOIDTK, INTTK, CHARTK);
    public static final Set<TokenType> UNARY_OP = set(PLUS, MINU, NOT);
    public static final Set<TokenType> L_VAL = set(IDENFR);

    // 基本表达式与一元表达式
    public static final Set<TokenType> PRIMARY_EXP = union(
            branch(set(LPARENT)),
            branch(L_VAL),
            branch(NUMBER));
    public static final Set<TokenType> UNARY_FUNCTION_CALL = set(IDENFR);
    public static final Set<TokenType> UNARY_CAST = set(LPARENT);
    public static final Set<TokenType> UNARY_EXP = union(
            branch(PRIMARY_EXP),
            branch(UNARY_OP),
            branch(UNARY_FUNCTION_CALL),
            branch(UNARY_CAST));

    // 算术表达式
    public static final Set<TokenType> MUL_EXP = union(branch(UNARY_EXP));
    public static final Set<TokenType> ADD_EXP = union(branch(MUL_EXP));
    public static final Set<TokenType> EXP = union(branch(ADD_EXP));
    public static final Set<TokenType> CONST_EXP = union(branch(ADD_EXP));

    // 条件表达式
    public static final Set<TokenType> REL_EXP = union(branch(ADD_EXP));
    public static final Set<TokenType> EQ_EXP = union(branch(REL_EXP));
    public static final Set<TokenType> L_AND_EXP = union(branch(EQ_EXP));
    public static final Set<TokenType> L_OR_EXP = union(branch(L_AND_EXP));
    public static final Set<TokenType> COND = union(branch(L_OR_EXP));

    // 初值 声明和函数
    public static final Set<TokenType> CONST_INIT_VAL = union(
            branch(CONST_EXP),
            branch(set(LBRACE)),
            branch(set(STRCON)));
    public static final Set<TokenType> INIT_VAL = union(
            branch(EXP),
            branch(set(LBRACE)),
            branch(set(STRCON)));
    public static final Set<TokenType> CONST_DEF = set(IDENFR);
    public static final Set<TokenType> VAR_DEF = set(IDENFR);
    public static final Set<TokenType> CONST_DECL = set(CONSTTK);
    public static final Set<TokenType> VAR_DECL = union(
            branch(set(STATICTK)),
            branch(B_TYPE));
    public static final Set<TokenType> DECL = union(
            branch(CONST_DECL),
            branch(VAR_DECL));
    public static final Set<TokenType> FUNC_F_PARAM = union(branch(B_TYPE));
    public static final Set<TokenType> FUNC_F_PARAMS = union(
            branch(FUNC_F_PARAM));
    public static final Set<TokenType> FUNC_DEF = union(branch(FUNC_TYPE));
    public static final Set<TokenType> MAIN_FUNC_DEF = set(INTTK);

    // 语句 语句块与编译单元
    public static final Set<TokenType> CASE_STMT = set(CASETK, DEFAULTTK);
    public static final Set<TokenType> BLOCK = set(LBRACE);
    public static final Set<TokenType> STMT_ASSIGN = union(branch(L_VAL));
    public static final Set<TokenType> STMT_EXP = union(
            branch(EXP),
            branch(set(SEMICN)));
    public static final Set<TokenType> STMT = union(
            branch(STMT_ASSIGN),
            branch(STMT_EXP),
            branch(BLOCK),
            branch(set(IFTK)),
            branch(set(WHILETK)),
            branch(set(SWITCHTK)),
            branch(set(BREAKTK)),
            branch(set(CONTINUETK)),
            branch(set(RETURNTK)),
            branch(set(PRINTFTK)));
    public static final Set<TokenType> BLOCK_ITEM = union(
            branch(DECL),
            branch(STMT));
    public static final Set<TokenType> COMP_UNIT = union(
            branch(DECL),
            branch(FUNC_DEF),
            branch(MAIN_FUNC_DEF));

    public static boolean starts(Set<TokenType> first, TokenType token) {
        return token != null && first.contains(token);
    }

    private static Branch branch(Set<TokenType> first) {
        return new Branch(first);
    }

    private static Set<TokenType> union(Branch... branches) {
        EnumSet<TokenType> result = EnumSet.noneOf(TokenType.class);
        for (Branch branch : branches) {
            result.addAll(branch.first());
        }
        return Set.copyOf(result);
    }

    private static Set<TokenType> set(TokenType... tokens) {
        return tokens.length == 0
                ? Set.of()
                : Set.copyOf(Arrays.asList(tokens));
    }
}
