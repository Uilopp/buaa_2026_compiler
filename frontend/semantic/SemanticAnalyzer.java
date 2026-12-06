package frontend.semantic;

import frontend.error.CompileError;
import frontend.error.ErrorCode;
import frontend.lexer.Token;
import frontend.parser.Node;
import frontend.parser.NonTerminalNode;
import frontend.semantic.Type.BaseType;
import frontend.semantic.Type.FuncType;
import frontend.semantic.Type.ValueType;
import frontend.semantic.Type.VarType;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static frontend.error.ErrorCode.*;
import static frontend.lexer.TokenType.*;
import static frontend.parser.NonTerminalType.*;

// 遍历 CST，完成作用域、符号和类型检查
public final class SemanticAnalyzer {
    private record ParamInfo(NonTerminalNode declaration, String name, VarType type, int line) {
    }

    private final SymbolTable symbolTable = new SymbolTable();
    private final List<CompileError> errors = new ArrayList<>();
    private final List<Symbol> symbolOutput = new ArrayList<>();
    private final Deque<SwitchContext> switches = new ArrayDeque<>();
    private final Map<NonTerminalNode, ValueType> expressionTypes = new IdentityHashMap<>();
    private final Map<NonTerminalNode, Symbol.Variable> variableReferences = new IdentityHashMap<>();
    private final Map<NonTerminalNode, Symbol.Function> callTargets = new IdentityHashMap<>();
    private final Map<NonTerminalNode, Symbol> declarations = new IdentityHashMap<>();
    private final Map<Symbol.Variable, List<ConstantEvaluator.Constant>> constantValues = new IdentityHashMap<>();
    private final ConstantEvaluator constantEvaluator =
            new ConstantEvaluator(constantValues, this::constantVariable);
    private FuncType currentReturnType = null;
    private int loopDepth = 0;

    public SemanticResult analyze(Node cst) {
        if (!(cst instanceof NonTerminalNode root) || root.type() != COMP_UNIT) {
            throw new IllegalArgumentException("语法树根节点不是 CompUnit");
        }
        symbolTable.enterScope(); // 全局作用域固定为 1
        predefineLib();
        for (Node child : root.children()) {
            NonTerminalNode node = (NonTerminalNode) child;
            switch (node.type()) {
                case DECL -> analyzeDeclaration(node);
                case FUNC_DEF -> analyzeFunction(node);
                case MAIN_FUNC_DEF -> analyzeMainFunction(node);
                default -> throw new IllegalArgumentException("CompUnit 中出现未知节点 " + node.type());
            }
        }
        symbolTable.exitScope();
        List<Symbol> symbols = symbolOutput.stream()
                .sorted((a, b) -> Integer.compare(a.scopeId(), b.scopeId()))
                .toList();
        return new SemanticResult(errors, symbols, expressionTypes, variableReferences,
                callTargets, declarations, constantValues);
    }

    private void analyzeDeclaration(NonTerminalNode declaration) {
        NonTerminalNode body = (NonTerminalNode) declaration.children().get(0);
        BaseType base = baseType(body.children(B_TYPE).get(0));
        if (body.type() == CONST_DECL) {
            for (NonTerminalNode definition : body.children(CONST_DEF)) {
                analyzeConstDef(definition, base);
            }
        } else {
            boolean isStatic = body.token(STATICTK) != null;
            for (NonTerminalNode definition : body.children(VAR_DEF)) {
                analyzeVarDef(definition, base, isStatic);
            }
        }
    }

    private void analyzeConstDef(NonTerminalNode definition, BaseType base) {
        Token id = definition.token(IDENFR);
        VarType type = new VarType(base, true, false, definition.token(LBRACK) != null);
        defineVar(definition, id.lexeme(), type, id.line());
        int length = 1;
        for (NonTerminalNode dimension : definition.children(CONST_EXP)) {
            checkDimension(dimension, analyzeExpression(dimension));
            if (errors.isEmpty()) {
                length = constantEvaluator.evaluate(dimension).value();
            }
        }
        NonTerminalNode initializer = definition.children(CONST_INIT_VAL).get(0);
        analyzeConstInitVal(initializer, type, id.line());
        if (errors.isEmpty()) {
            Symbol.Variable symbol = (Symbol.Variable) declarations.get(definition);
            ValueType elementType = base == BaseType.INT ? ValueType.INT : ValueType.CHAR;
            constantValues.put(symbol, constantEvaluator.evaluateInitializer(
                    initializer, elementType, length, type.isArray()));
        }
    }

    private void analyzeVarDef(NonTerminalNode definition, BaseType base, boolean isStatic) {
        Token id = definition.token(IDENFR);
        VarType type = new VarType(base, false, isStatic, definition.token(LBRACK) != null);
        defineVar(definition, id.lexeme(), type, id.line());
        for (NonTerminalNode dimension : definition.children(CONST_EXP)) {
            checkDimension(dimension, analyzeExpression(dimension));
        }
        List<NonTerminalNode> initializers = definition.children(INIT_VAL);
        if (!initializers.isEmpty()) {
            analyzeInitVal(initializers.get(0), type, id.line());
        }
    }

    private void analyzeConstInitVal(NonTerminalNode initializer, VarType expected, int line) {
        boolean mismatch = false;
        if (initializer.token(LBRACE) != null) {
            mismatch = !expected.isArray();
            ValueType elementType = expected.base() == BaseType.INT
                    ? ValueType.INT : ValueType.CHAR;
            for (NonTerminalNode expression : initializer.children(CONST_EXP)) {
                mismatch |= elementType != analyzeExpression(expression);
            }
        } else if (initializer.token(STRCON) != null) {
            mismatch = expected.base() != BaseType.CHAR;
        } else {
            NonTerminalNode expression = initializer.children(CONST_EXP).get(0);
            mismatch = expected.valueType() != analyzeExpression(expression);
        }
        if (mismatch) {
            error(line, TYPE_MISMATCH);
        }
    }

    private void analyzeInitVal(NonTerminalNode initializer, VarType expected, int line) {
        boolean mismatch = false;
        if (initializer.token(LBRACE) != null) {
            mismatch = !expected.isArray();
            ValueType elementType = expected.base() == BaseType.INT
                    ? ValueType.INT : ValueType.CHAR;
            for (NonTerminalNode expression : initializer.children(EXP)) {
                mismatch |= elementType != analyzeExpression(expression);
            }
        } else if (initializer.token(STRCON) != null) {
            mismatch = expected.base() != BaseType.CHAR;
        } else {
            NonTerminalNode expression = initializer.children(EXP).get(0);
            mismatch = expected.valueType() != analyzeExpression(expression);
        }
        if (mismatch) {
            error(line, TYPE_MISMATCH);
        }
    }

    private void analyzeFunction(NonTerminalNode function) {
        Token id = function.token(IDENFR);
        FuncType returnType = funcType(function.children(FUNC_TYPE).get(0));
        List<ParamInfo> params = parameters(function);

        // 先定义函数名 函数体里才能递归调用
        defineFuncName(function, id, returnType, params);
        currentReturnType = returnType;
        symbolTable.enterScope(); // 形参和函数体共用一层作用域
        for (ParamInfo param : params) {
            defineVar(param.declaration(), param.name(), param.type(), param.line());
        }
        NonTerminalNode body = function.children(BLOCK).get(0);
        analyzeBlock(body, false);
        checkMissingReturn(body);
        symbolTable.exitScope();
        currentReturnType = null;
    }

    private void analyzeMainFunction(NonTerminalNode function) {
        currentReturnType = FuncType.INT;
        symbolTable.enterScope();
        NonTerminalNode body = function.children(BLOCK).get(0);
        analyzeBlock(body, false);
        checkMissingReturn(body);
        symbolTable.exitScope();
        currentReturnType = null;
    }

    private List<ParamInfo> parameters(NonTerminalNode function) {
        List<ParamInfo> result = new ArrayList<>();
        for (NonTerminalNode params : function.children(FUNC_F_PARAMS)) {
            for (NonTerminalNode param : params.children(FUNC_F_PARAM)) {
                Token id = param.token(IDENFR);
                BaseType base = baseType(param.children(B_TYPE).get(0));
                VarType type = new VarType(base, false, false, param.token(LBRACK) != null);
                result.add(new ParamInfo(param, id.lexeme(), type, id.line()));
            }
        }
        return result;
    }

    private FuncType funcType(NonTerminalNode node) {
        return switch (node.firstToken().type()) {
            case VOIDTK -> FuncType.VOID;
            case INTTK -> FuncType.INT;
            default -> FuncType.CHAR;
        };
    }

    private void analyzeBlock(NonTerminalNode block, boolean createScope) {
        if (createScope) {
            symbolTable.enterScope();
        }
        for (NonTerminalNode item : block.children(BLOCK_ITEM)) {
            NonTerminalNode body = (NonTerminalNode) item.children().get(0);
            if (body.type() == DECL) {
                analyzeDeclaration(body);
            } else {
                analyzeStatement(body);
            }
        }
        if (createScope) {
            symbolTable.exitScope();
        }
    }

    private void analyzeStatement(NonTerminalNode statement) {
        List<NonTerminalNode> nestedBlocks = statement.children(BLOCK);
        if (!nestedBlocks.isEmpty()) {
            analyzeBlock(nestedBlocks.get(0), true);
            return;
        }
        if (statement.token(IFTK) != null) {
            analyzeExpression(statement.children(COND).get(0));
            for (NonTerminalNode nested : statement.children(STMT)) {
                analyzeStatement(nested);
            }
            return;
        }
        if (statement.token(WHILETK) != null) {
            analyzeExpression(statement.children(COND).get(0));
            loopDepth++;
            for (NonTerminalNode nested : statement.children(STMT)) {
                analyzeStatement(nested);
            }
            loopDepth--;
            return;
        }
        if (statement.token(SWITCHTK) != null) {
            ValueType conditionType = analyzeExpression(statement.children(EXP).get(0));
            switches.push(new SwitchContext(conditionType));
            for (NonTerminalNode caseStatement : statement.children(CASE_STMT)) {
                analyzeCaseStatement(caseStatement);
            }
            switches.pop();
            return;
        }
        if (statement.token(BREAKTK) != null) {
            Token keyword = statement.token(BREAKTK);
            if (loopDepth == 0 && switches.isEmpty()) {
                error(keyword.line(), INVALID_BREAK_CONTINUE);
            }
            return;
        }
        if (statement.token(CONTINUETK) != null) {
            if (loopDepth == 0) {
                error(statement.token(CONTINUETK).line(), INVALID_BREAK_CONTINUE);
            }
            return;
        }
        if (statement.token(RETURNTK) != null) {
            List<NonTerminalNode> values = statement.children(EXP);
            ValueType valueType = values.isEmpty() ? null : analyzeExpression(values.get(0));
            checkReturn(statement.token(RETURNTK), values.isEmpty() ? null : values.get(0), valueType);
            return;
        }
        if (statement.token(PRINTFTK) != null) {
            List<ValueType> argTypes = new ArrayList<>();
            for (NonTerminalNode argument : statement.children(EXP)) {
                argTypes.add(analyzeExpression(argument));
            }
            checkPrintf(statement.token(PRINTFTK), statement.token(STRCON), argTypes);
            return;
        }
        if (statement.token(ASSIGN) != null && !statement.children(L_VAL).isEmpty()) {
            NonTerminalNode lval = statement.children(L_VAL).get(0);
            ValueType left = analyzeLVal(lval);
            ValueType right = analyzeExpression(statement.children(EXP).get(0));
            checkAssignment(lval, left, right);
            return;
        }
        for (NonTerminalNode expression : statement.children(EXP)) {
            analyzeExpression(expression);
        }
    }

    private void analyzeCaseStatement(NonTerminalNode statement) {
        Token start = statement.firstToken();
        SwitchContext context = switches.peek();
        if (start.type() == CASETK) {
            NonTerminalNode number = statement.children(NUMBER).get(0);
            ValueType numberType = analyzeNumber(number);
            Token value = number.firstToken();
            int key = value.type() == INTCON
                    ? Integer.parseInt(value.lexeme()) : decodeChar(value.lexeme());
            if (!context.caseKeys.add(key)) {
                error(start.line(), DUPLICATE_SWITCH_LABEL);
            }
            if (numberType != context.condType) {
                error(start.line(), TYPE_MISMATCH);
            }
        } else {
            if (context.hasDefault) {
                error(start.line(), DUPLICATE_SWITCH_LABEL);
            }
            context.hasDefault = true;
        }
        for (NonTerminalNode nested : statement.children(STMT)) {
            analyzeStatement(nested);
        }
    }

    private ValueType analyzeExpression(NonTerminalNode expression) {
        ValueType result = switch (expression.type()) {
            case EXP, CONST_EXP, COND -> analyzeExpression(singleChild(expression));
            case L_OR_EXP, L_AND_EXP, EQ_EXP, REL_EXP, ADD_EXP, MUL_EXP ->
                    analyzeLeftAssociative(expression);
            case UNARY_EXP -> analyzeUnary(expression);
            case PRIMARY_EXP -> analyzePrimary(expression);
            case L_VAL -> analyzeLVal(expression);
            case NUMBER -> analyzeNumber(expression);
            default -> throw new IllegalArgumentException("未知表达式节点 " + expression.type());
        };
        expressionTypes.put(expression, result);
        return result;
    }

    private ValueType analyzeLeftAssociative(NonTerminalNode expression) {
        List<Node> children = expression.children();
        if (children.size() == 1) {
            return analyzeExpression((NonTerminalNode) children.get(0));
        }
        ValueType leftType = analyzeExpression((NonTerminalNode) children.get(0));
        Token operator = ((frontend.parser.TerminalNode) children.get(1)).token();
        ValueType rightType = analyzeExpression((NonTerminalNode) children.get(2));
        if (!isScalar(leftType) || !isScalar(rightType) || leftType != rightType) {
            error(operator.line(), TYPE_MISMATCH);
        }
        return switch (operator.type()) {
            case LSS, GRE, LEQ, GEQ, EQL, NEQ, AND, OR -> ValueType.INT;
            default -> isScalar(leftType) ? leftType : ValueType.INT;
        };
    }

    private ValueType analyzeUnary(NonTerminalNode expression) {
        List<NonTerminalNode> unaryOperators = expression.children(UNARY_OP);
        if (!unaryOperators.isEmpty()) {
            Token operator = unaryOperators.get(0).firstToken();
            ValueType operand = analyzeExpression(expression.children(UNARY_EXP).get(0));
            if (!isScalar(operand)) {
                error(operator.line(), TYPE_MISMATCH);
                return ValueType.INT;
            }
            return operator.type() == NOT ? ValueType.INT : operand;
        }
        List<NonTerminalNode> targetTypes = expression.children(B_TYPE);
        if (!targetTypes.isEmpty()) {
            ValueType operand = analyzeExpression(expression.children(UNARY_EXP).get(0));
            if (!isScalar(operand)) {
                error(expression.token(LPARENT).line(), TYPE_MISMATCH);
            }
            return baseType(targetTypes.get(0)) == BaseType.INT ? ValueType.INT : ValueType.CHAR;
        }
        Token id = expression.token(IDENFR);
        if (id != null) {
            List<ValueType> args = new ArrayList<>();
            for (NonTerminalNode params : expression.children(FUNC_R_PARAMS)) {
                for (NonTerminalNode argument : params.children(EXP)) {
                    args.add(analyzeExpression(argument));
                }
            }
            return checkCall(expression, id, args);
        }
        return analyzePrimary(expression.children(PRIMARY_EXP).get(0));
    }

    private ValueType analyzePrimary(NonTerminalNode expression) {
        if (expression.token(LPARENT) != null) {
            return analyzeExpression(expression.children(EXP).get(0));
        }
        List<NonTerminalNode> lvals = expression.children(L_VAL);
        if (!lvals.isEmpty()) {
            return analyzeLVal(lvals.get(0));
        }
        return analyzeNumber(expression.children(NUMBER).get(0));
    }

    private ValueType analyzeLVal(NonTerminalNode lval) {
        Token id = lval.token(IDENFR);
        Symbol symbol = symbolTable.lookup(id.lexeme());
        Symbol.Variable variable = null;
        ValueType result = ValueType.INT;
        if (symbol == null) {
            error(id.line(), UNDEFINED_NAME);
        } else if (symbol instanceof Symbol.Variable found) {
            variable = found;
            variableReferences.put(lval, found);
            result = found.varType().valueType();
        } else {
            error(id.line(), TYPE_MISMATCH);
        }
        List<NonTerminalNode> indices = lval.children(EXP);
        if (!indices.isEmpty()) {
            ValueType indexType = analyzeExpression(indices.get(0));
            if (variable != null
                    && (indexType != ValueType.INT || !variable.varType().isArray())) {
                error(id.line(), TYPE_MISMATCH);
            }
            if (variable != null) {
                result = variable.varType().base() == BaseType.INT
                        ? ValueType.INT : ValueType.CHAR;
            }
        }
        expressionTypes.put(lval, result);
        return result;
    }

    private ValueType analyzeNumber(NonTerminalNode number) {
        ValueType result = number.firstToken().type() == INTCON ? ValueType.INT : ValueType.CHAR;
        expressionTypes.put(number, result);
        return result;
    }

    private NonTerminalNode singleChild(NonTerminalNode node) {
        return (NonTerminalNode) node.children().get(0);
    }

    private void predefineLib() {
        defineLib("get_int", FuncType.INT, List.of());
        defineLib("get_char", FuncType.CHAR, List.of());
        defineLib("get_string", FuncType.VOID, List.of(ValueType.CHAR_ARRAY, ValueType.INT));
        defineLib("put_int", FuncType.VOID, List.of(ValueType.INT));
        defineLib("put_char", FuncType.VOID, List.of(ValueType.CHAR));
        defineLib("put_str", FuncType.VOID, List.of(ValueType.CHAR_ARRAY));
        defineLib("put_string", FuncType.VOID, List.of(ValueType.CHAR_ARRAY));
    }

    private void defineLib(String name, FuncType returnType, List<ValueType> params) {
        symbolTable.define(new Symbol.Function(name, returnType, params,
                symbolTable.currentScopeId()));
    }

    private Symbol.Variable constantVariable(NonTerminalNode lval) {
        Symbol.Variable resolved = variableReferences.get(lval);
        if (resolved != null) {
            return resolved;
        }
        Symbol symbol = symbolTable.lookup(lval.token(IDENFR).lexeme());
        return symbol instanceof Symbol.Variable variable ? variable : null;
    }

    private void defineVar(NonTerminalNode declaration, String name, VarType type, int line) {
        Symbol.Variable variable = new Symbol.Variable(name, type, symbolTable.currentScopeId());
        declarations.put(declaration, variable);
        defineSymbol(variable, line);
    }

    private void defineFuncName(NonTerminalNode declaration, Token id, FuncType returnType,
                                List<ParamInfo> params) {
        List<ValueType> paramTypes = params.stream()
                .map(param -> param.type().valueType())
                .toList();
        Symbol function = new Symbol.Function(id.lexeme(), returnType, paramTypes,
                symbolTable.currentScopeId());
        declarations.put(declaration, function);
        defineSymbol(function, id.line());
    }

    private void defineSymbol(Symbol symbol, int line) {
        if (symbolTable.define(symbol) == null) {
            error(line, REDEFINED_NAME);
        } else {
            symbolOutput.add(symbol);
        }
    }

    private void checkDimension(NonTerminalNode dimension, ValueType type) {
        if (type != ValueType.INT) {
            error(dimension.line(), TYPE_MISMATCH);
        }
    }

    private void checkAssignment(NonTerminalNode lval, ValueType left, ValueType right) {
        Token id = lval.token(IDENFR);
        if (!(symbolTable.lookup(id.lexeme()) instanceof Symbol.Variable variable)) {
            return; // 前面已经报过错
        }
        if (variable.varType().isConst()) {
            error(id.line(), ASSIGN_TO_CONST);
        }
        if (left != right) {
            error(id.line(), TYPE_MISMATCH);
        }
    }

    private void checkReturn(Token returnToken, NonTerminalNode value, ValueType valueType) {
        if (currentReturnType == FuncType.VOID) {
            if (value != null) {
                error(returnToken.line(), RETURN_VALUE_IN_VOID_FUNC);
            }
            return;
        }
        if (value == null) {
            error(returnToken.line(), TYPE_MISMATCH);
            return;
        }
        ValueType expected = currentReturnType == FuncType.INT
                ? ValueType.INT : ValueType.CHAR;
        if (valueType != expected) {
            error(returnToken.line(), TYPE_MISMATCH);
        }
    }

    private void checkPrintf(Token printfToken, Token format, List<ValueType> args) {
        List<Character> specs = parseFormat(format.lexeme());
        if (specs.size() != args.size()) {
            error(printfToken.line(), PRINTF_FORMAT_MISMATCH);
            return;
        }
        for (int i = 0; i < args.size(); i++) {
            ValueType actual = args.get(i);
            boolean ok = switch (specs.get(i)) {
                case 'd' -> actual == ValueType.INT;
                case 'c' -> actual == ValueType.CHAR;
                case 's' -> actual == ValueType.CHAR_ARRAY;
                default -> true;
            };
            if (!ok) {
                error(printfToken.line(), TYPE_MISMATCH);
            }
        }
    }

    private List<Character> parseFormat(String format) {
        List<Character> specs = new ArrayList<>();
        for (int i = 0; i < format.length(); i++) {
            if (format.charAt(i) == '%' && i + 1 < format.length()) {
                char next = format.charAt(i + 1);
                if (next == 'd' || next == 'c' || next == 's') {
                    specs.add(next);
                    i++;
                }
            }
        }
        return specs;
    }

    private ValueType checkCall(NonTerminalNode callNode, Token id, List<ValueType> args) {
        Symbol symbol = symbolTable.lookup(id.lexeme());
        if (symbol == null) {
            error(id.line(), UNDEFINED_NAME);
            return ValueType.INT;
        }
        if (!(symbol instanceof Symbol.Function function)) {
            error(id.line(), TYPE_MISMATCH);
            return ValueType.INT;
        }
        callTargets.put(callNode, function);
        if (args.size() != function.params().size()) {
            error(id.line(), PARAM_COUNT_MISMATCH);
            return functionResultType(function.returnType());
        }
        for (int i = 0; i < args.size(); i++) {
            if (args.get(i) != function.params().get(i)) {
                error(id.line(), TYPE_MISMATCH);
            }
        }
        return functionResultType(function.returnType());
    }

    private ValueType functionResultType(FuncType returnType) {
        return switch (returnType) {
            case INT -> ValueType.INT;
            case CHAR -> ValueType.CHAR;
            case VOID -> ValueType.VOID;
        };
    }

    private boolean isScalar(ValueType type) {
        return type == ValueType.INT || type == ValueType.CHAR;
    }

    private void checkMissingReturn(NonTerminalNode body) {
        if (currentReturnType == FuncType.VOID) {
            return;
        }
        List<NonTerminalNode> items = body.children(BLOCK_ITEM);
        boolean hasFinalReturn = false;
        if (!items.isEmpty()) {
            NonTerminalNode last = items.get(items.size() - 1);
            if (last.children().get(0) instanceof NonTerminalNode statement) {
                hasFinalReturn = statement.type() == STMT && statement.token(RETURNTK) != null;
            }
        }
        if (!hasFinalReturn) {
            error(body.token(RBRACE).line(), MISSING_RETURN);
        }
    }

    private BaseType baseType(NonTerminalNode node) {
        return node.firstToken().type() == INTTK ? BaseType.INT : BaseType.CHAR;
    }

    private char decodeChar(String lexeme) {
        String inner = lexeme.substring(1, lexeme.length() - 1);
        if (inner.isEmpty()) {
            return '\0';
        }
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

    private void error(int line, ErrorCode code) {
        errors.add(new CompileError(line, code));
    }

    private static final class SwitchContext {
        private final ValueType condType;
        private final Set<Integer> caseKeys = new HashSet<>();
        private boolean hasDefault = false;

        private SwitchContext(ValueType condType) {
            this.condType = condType;
        }
    }
}
