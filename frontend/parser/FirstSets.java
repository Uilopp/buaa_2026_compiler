package frontend.parser;

import frontend.lexer.TokenType;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;

import static frontend.lexer.TokenType.*;

public final class FirstSets {
    private record Branch(String name, Set<TokenType> first) {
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
    public static final Set<TokenType> PRIMARY_EXP = union("PrimaryExp",
            branch("ParenthesizedExp", set(LPARENT)),
            branch("LVal", L_VAL),
            branch("Number", NUMBER));
    public static final Set<TokenType> UNARY_FUNCTION_CALL = set(IDENFR);
    public static final Set<TokenType> UNARY_CAST = set(LPARENT);
    public static final Set<TokenType> UNARY_EXP = union("UnaryExp",
            branch("PrimaryExp", PRIMARY_EXP),
            branch("UnaryOp", UNARY_OP),
            branch("Call", UNARY_FUNCTION_CALL),
            branch("Cast", UNARY_CAST));

    // 算术表达式
    public static final Set<TokenType> MUL_EXP = union("MulExp", branch("UnaryExp", UNARY_EXP));
    public static final Set<TokenType> ADD_EXP = union("AddExp", branch("MulExp", MUL_EXP));
    public static final Set<TokenType> EXP = union("Exp", branch("AddExp", ADD_EXP));
    public static final Set<TokenType> CONST_EXP = union("ConstExp", branch("AddExp", ADD_EXP));

    // 条件表达式
    public static final Set<TokenType> REL_EXP = union("RelExp", branch("AddExp", ADD_EXP));
    public static final Set<TokenType> EQ_EXP = union("EqExp", branch("RelExp", REL_EXP));
    public static final Set<TokenType> L_AND_EXP = union("LAndExp", branch("EqExp", EQ_EXP));
    public static final Set<TokenType> L_OR_EXP = union("LOrExp", branch("LAndExp", L_AND_EXP));
    public static final Set<TokenType> COND = union("Cond", branch("LOrExp", L_OR_EXP));

    // 初值 声明和函数
    public static final Set<TokenType> CONST_INIT_VAL = union("ConstInitVal",
            branch("ConstExp", CONST_EXP),
            branch("List", set(LBRACE)),
            branch("StringConst", set(STRCON)));
    public static final Set<TokenType> INIT_VAL = union("InitVal",
            branch("Exp", EXP),
            branch("List", set(LBRACE)),
            branch("StringConst", set(STRCON)));
    public static final Set<TokenType> CONST_DEF = set(IDENFR);
    public static final Set<TokenType> VAR_DEF = set(IDENFR);
    public static final Set<TokenType> CONST_DECL = set(CONSTTK);
    public static final Set<TokenType> VAR_DECL = union("VarDecl",
            branch("Static", set(STATICTK)),
            branch("BType", B_TYPE));
    public static final Set<TokenType> DECL = union("Decl",
            branch("ConstDecl", CONST_DECL),
            branch("VarDecl", VAR_DECL));
    public static final Set<TokenType> FUNC_F_PARAM = union("FuncFParam", branch("BType", B_TYPE));
    public static final Set<TokenType> FUNC_F_PARAMS = union("FuncFParams",
            branch("FuncFParam", FUNC_F_PARAM));
    public static final Set<TokenType> FUNC_DEF = union("FuncDef", branch("FuncType", FUNC_TYPE));
    public static final Set<TokenType> MAIN_FUNC_DEF = set(INTTK);

    // 语句 语句块与编译单元
    public static final Set<TokenType> CASE_STMT = set(CASETK, DEFAULTTK);
    public static final Set<TokenType> BLOCK = set(LBRACE);
    public static final Set<TokenType> STMT_ASSIGN = union("StmtAssign", branch("LVal", L_VAL));
    public static final Set<TokenType> STMT_EXP = union("StmtExp",
            branch("Exp", EXP),
            branch("Empty", set(SEMICN)));
    public static final Set<TokenType> STMT = union("Stmt",
            branch("Assign", STMT_ASSIGN),
            branch("ExpStmt", STMT_EXP),
            branch("Block", BLOCK),
            branch("If", set(IFTK)),
            branch("While", set(WHILETK)),
            branch("Switch", set(SWITCHTK)),
            branch("Break", set(BREAKTK)),
            branch("Continue", set(CONTINUETK)),
            branch("Return", set(RETURNTK)),
            branch("Printf", set(PRINTFTK)));
    public static final Set<TokenType> BLOCK_ITEM = union("BlockItem",
            branch("Decl", DECL),
            branch("Stmt", STMT));
    public static final Set<TokenType> COMP_UNIT = union("CompUnit",
            branch("Decl", DECL),
            branch("FuncDef", FUNC_DEF),
            branch("MainFuncDef", MAIN_FUNC_DEF));

    public static boolean starts(Set<TokenType> first, TokenType token) {
        return token != null && first.contains(token);
    }

    private static Branch branch(String name, Set<TokenType> first) {
        return new Branch(name, first);
    }

    private static Set<TokenType> union(String nonTerminal, Branch... branches) {
        EnumSet<TokenType> result = EnumSet.noneOf(TokenType.class);
        for (Branch branch : branches) {
            result.addAll(branch.first());
        }
        // 默认不输出 FIRST 集诊断，避免编译阶段产生无关 I/O
        return Set.copyOf(result);
    }

    private static void printConflicts(String nonTerminal, Branch[] branches) {
        for (int i = 0; i < branches.length; i++) {
            for (int j = i + 1; j < branches.length; j++) {
                Branch left = branches[i];
                Branch right = branches[j];
                EnumSet<TokenType> intersection = EnumSet.noneOf(TokenType.class);
                intersection.addAll(left.first());
                intersection.retainAll(right.first());
                if (!intersection.isEmpty()) {
                    System.err.println(nonTerminal + " 的 " + left.name() + " 与 "
                            + right.name() + " 存在 FIRST 集冲突");
                    System.err.println(left.name() + " FIRST = " + left.first());
                    System.err.println(right.name() + " FIRST = " + right.first());
                    System.err.println("交集 = " + intersection);
                }
            }
        }
    }

    private static Set<TokenType> set(TokenType... tokens) {
        return tokens.length == 0
                ? Set.of()
                : Set.copyOf(Arrays.asList(tokens));
    }
}
