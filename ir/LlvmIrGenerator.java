package ir;

import ir.model.*;
import frontend.lexer.Token;
import frontend.parser.Node;
import frontend.parser.NonTerminalNode;
import frontend.parser.NonTerminalType;
import frontend.parser.TerminalNode;
import frontend.semantic.ConstantEvaluator;
import frontend.semantic.ConstantEvaluator.Constant;
import frontend.semantic.SemanticResult;
import frontend.semantic.Symbol;
import frontend.semantic.Type.ValueType;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static frontend.lexer.TokenType.*;
import static frontend.parser.NonTerminalType.*;

// 遍历 CST 生成源变量内存化 临时值 SSA 的 LLVM 12 风格 IR
public final class LlvmIrGenerator {
    private record ParameterInfo(String name, IrType type, boolean array) {
    }

    private record FunctionInfo(String targetName, IrType returnType,
                                List<ParameterInfo> parameters, boolean runtime) {
    }

    private static final class VariableBinding {
        private final IrType elementType;
        private final IrValue address;
        private final boolean array;
        private final boolean arrayParameter;
        private final int arrayLength;

        private VariableBinding(IrType elementType, IrValue address,
                                boolean array, boolean arrayParameter, int arrayLength) {
            this.elementType = elementType;
            this.address = address;
            this.array = array;
            this.arrayParameter = arrayParameter;
            this.arrayLength = arrayLength;
        }
    }

    private ConstantEvaluator constantEvaluator;
    private final Map<String, FunctionInfo> runtimeFunctions = new LinkedHashMap<>();
    private final Map<Symbol.Function, FunctionInfo> functionInfos = new IdentityHashMap<>();
    private final Map<NonTerminalNode, FunctionInfo> functionDefinitions = new IdentityHashMap<>();
    private final Map<Symbol.Variable, VariableBinding> variableBindings = new IdentityHashMap<>();
    private final Deque<String> breakTargets = new ArrayDeque<>();
    private final Deque<String> continueTargets = new ArrayDeque<>();
    private final Set<String> usedGlobalNames = new HashSet<>();

    private IrModule module;
    private SemanticResult semantic;
    private IrFunction currentFunction;
    private IrBasicBlock currentBlock;
    private int temporaryCounter;
    private int labelCounter;
    private int staticCounter;
    private int stringCounter;

    public IrModule generate(Node cst, SemanticResult semantic) {
        if (!(cst instanceof NonTerminalNode root) || root.type() != COMP_UNIT) {
            throw new IllegalArgumentException("语法树根节点不是 CompUnit");
        }
        module = new IrModule();
        this.semantic = semantic;
        this.constantEvaluator = new ConstantEvaluator(semantic.constantValues(), semantic::variableOf);
        runtimeFunctions.clear();
        functionInfos.clear();
        functionDefinitions.clear();
        variableBindings.clear();
        usedGlobalNames.clear();
        reserveSourceNames(root);
        registerRuntimeFunctions();
        registerSourceFunctions(root);
        for (NonTerminalNode declaration : root.children(DECL)) {
            generateDeclaration(declaration);
        }
        for (Node child : root.children()) {
            NonTerminalNode node = (NonTerminalNode) child;
            if (node.type() == FUNC_DEF || node.type() == MAIN_FUNC_DEF) {
                generateFunction(node);
            }
        }
        return module;
    }

    private void reserveSourceNames(NonTerminalNode root) {
        for (NonTerminalNode declaration : root.children(DECL)) {
            NonTerminalNode body = (NonTerminalNode) declaration.children().get(0);
            if (body.type() == CONST_DECL) {
                for (NonTerminalNode definition : body.children(CONST_DEF)) {
                    usedGlobalNames.add(definition.token(IDENFR).lexeme());
                }
            } else {
                for (NonTerminalNode definition : body.children(VAR_DEF)) {
                    usedGlobalNames.add(definition.token(IDENFR).lexeme());
                }
            }
        }
        for (NonTerminalNode function : root.children(FUNC_DEF)) {
            usedGlobalNames.add(function.token(IDENFR).lexeme());
        }
        usedGlobalNames.add("main");
    }

    private void registerRuntimeFunctions() {
        addRuntime("get_int", IrType.I32, List.of());
        addRuntime("get_char", IrType.I8, List.of());
        addRuntime("get_string", IrType.VOID, List.of(
                new ParameterInfo("buffer", IrType.pointerTo(IrType.I8), true),
                new ParameterInfo("max_len", IrType.I32, false)));
        addRuntime("put_int", IrType.VOID,
                List.of(new ParameterInfo("value", IrType.I32, false)));
        addRuntime("put_char", IrType.VOID,
                List.of(new ParameterInfo("value", IrType.I8, false)));
        FunctionInfo putString = new FunctionInfo("put_string", IrType.VOID,
                List.of(new ParameterInfo("value", IrType.pointerTo(IrType.I8), true)), true);
        runtimeFunctions.put("put_string", putString);
        runtimeFunctions.put("put_str", putString);
        for (Symbol.Function symbol : semantic.callTargets().values()) {
            FunctionInfo runtime = runtimeFunctions.get(symbol.name());
            if (runtime != null) {
                functionInfos.put(symbol, runtime);
            }
        }
    }

    private void addRuntime(String name, IrType returnType, List<ParameterInfo> parameters) {
        runtimeFunctions.put(name, new FunctionInfo(name, returnType, parameters, true));
    }

    private void registerSourceFunctions(NonTerminalNode root) {
        for (Node child : root.children()) {
            NonTerminalNode node = (NonTerminalNode) child;
            if (node.type() == MAIN_FUNC_DEF) {
                functionDefinitions.put(node,
                        new FunctionInfo("main", IrType.I32, List.of(), false));
                continue;
            }
            if (node.type() != FUNC_DEF) {
                continue;
            }
            String name = node.token(IDENFR).lexeme();
            IrType returnType = typeFromToken(node.children(FUNC_TYPE).get(0).firstToken());
            List<ParameterInfo> parameters = new ArrayList<>();
            List<NonTerminalNode> parameterLists = node.children(FUNC_F_PARAMS);
            if (!parameterLists.isEmpty()) {
                for (NonTerminalNode parameter : parameterLists.get(0).children(FUNC_F_PARAM)) {
                    IrType elementType = typeFromToken(parameter.children(B_TYPE).get(0).firstToken());
                    boolean array = parameter.token(LBRACK) != null;
                    parameters.add(new ParameterInfo(parameter.token(IDENFR).lexeme(),
                            array ? IrType.pointerTo(elementType) : elementType, array));
                }
            }
            FunctionInfo info = new FunctionInfo(name, returnType, List.copyOf(parameters), false);
            functionDefinitions.put(node, info);
            functionInfos.put((Symbol.Function) semantic.declarationOf(node), info);
        }
    }

    private void generateFunction(NonTerminalNode node) {
        FunctionInfo info = functionDefinitions.get(node);
        List<NonTerminalNode> parameterNodes = parameterNodes(node);
        List<IrRegister> parameters = new ArrayList<>();
        for (int i = 0; i < info.parameters().size(); i++) {
            parameters.add(new IrRegister("_arg" + i, info.parameters().get(i).type()));
        }
        currentFunction = new IrFunction(info.targetName(), info.returnType(), parameters);
        module.addFunction(currentFunction);
        temporaryCounter = 0;
        labelCounter = 0;
        currentBlock = new IrBasicBlock("entry");
        currentFunction.addBasicBlock(currentBlock);

        for (int i = 0; i < info.parameters().size(); i++) {
            ParameterInfo parameter = info.parameters().get(i);
            IrRegister argument = parameters.get(i);
            IrRegister address = emitAlloca(parameter.type());
            emit(new IrStore(argument, address));
            VariableBinding binding = new VariableBinding(parameter.array()
                            ? parameter.type().elementType() : parameter.type(),
                    address, parameter.array(), parameter.array(), -1);
            Symbol.Variable symbol = (Symbol.Variable) semantic.declarationOf(parameterNodes.get(i));
            variableBindings.put(symbol, binding);
        }

        generateBlock(node.children(BLOCK).get(0));
        for (IrBasicBlock block : currentFunction.basicBlocks()) {
            if (!block.isTerminated()) {
                currentBlock = block;
                if (currentFunction.returnType() == IrType.VOID) {
                    emit(new IrReturn(null));
                } else {
                    emit(new IrReturn(zero(currentFunction.returnType())));
                }
            }
        }
        currentFunction = null;
        currentBlock = null;
    }

    private List<NonTerminalNode> parameterNodes(NonTerminalNode function) {
        List<NonTerminalNode> parameterLists = function.children(FUNC_F_PARAMS);
        if (parameterLists.isEmpty()) {
            return List.of();
        }
        return parameterLists.get(0).children(FUNC_F_PARAM);
    }

    // 变量与常量声明
    private void generateDeclaration(NonTerminalNode declaration) {
        NonTerminalNode body = (NonTerminalNode) declaration.children().get(0);
        if (body.type() == CONST_DECL) {
            IrType elementType = typeFromToken(body.children(B_TYPE).get(0).firstToken());
            for (NonTerminalNode definition : body.children(CONST_DEF)) {
                generateVariable(definition, elementType, true, false);
            }
        } else {
            IrType elementType = typeFromToken(body.children(B_TYPE).get(0).firstToken());
            boolean isStatic = body.token(STATICTK) != null;
            for (NonTerminalNode definition : body.children(VAR_DEF)) {
                generateVariable(definition, elementType, false, isStatic);
            }
        }
    }

    private void generateVariable(NonTerminalNode definition, IrType elementType,
                                  boolean isConst, boolean isStatic) {
        String name = definition.token(IDENFR).lexeme();
        boolean array = definition.token(LBRACK) != null;
        int length = 1;
        if (array) {
            List<NonTerminalNode> dimensions = definition.children(CONST_EXP);
            length = constantEvaluator.evaluate(dimensions.get(0)).value();
            if (length <= 0) {
                throw new IllegalArgumentException("数组 " + name + " 的长度必须大于 0");
            }
        }
        IrType valueType = array ? IrType.arrayOf(elementType, length) : elementType;
        NonTerminalNode initializer = firstChild(definition, CONST_INIT_VAL, INIT_VAL);
        List<IrConstant> constants = isConst ? constantInitializer(initializer, valueType) : null;
        boolean globalStorage = currentFunction == null || isStatic;
        VariableBinding binding;

        if (globalStorage) {
            String targetName = currentFunction == null ? name
                    : freshGlobalName("__static_" + currentFunction.name() + "_"
                    + (staticCounter++) + "_" + name);
            IrGlobalVariable global = new IrGlobalVariable(targetName, valueType,
                    constants != null ? constants : constantInitializer(initializer, valueType), false);
            module.addGlobal(global);
            binding = new VariableBinding(elementType, global, array, false, length);
        } else {
            IrRegister address = emitAlloca(valueType);
            binding = new VariableBinding(elementType, address, array, false, length);
        }
        Symbol.Variable symbol = (Symbol.Variable) semantic.declarationOf(definition);
        variableBindings.put(symbol, binding);

        if (!globalStorage && initializer != null) {
            generateLocalInitializer(binding, initializer, isConst);
        }
    }

    private List<IrConstant> constantInitializer(NonTerminalNode initializer, IrType valueType) {
        int length = valueType.isArray() ? valueType.arrayLength() : 1;
        IrType elementType = valueType.isArray() ? valueType.elementType() : valueType;
        frontend.semantic.Type.ValueType semanticType = elementType == IrType.I8
                ? frontend.semantic.Type.ValueType.CHAR : frontend.semantic.Type.ValueType.INT;
        return constantEvaluator.evaluateInitializer(initializer, semanticType, length, valueType.isArray())
                .stream()
                .map(value -> new IrConstant(elementType, value.value()))
                .toList();
    }

    private void generateLocalInitializer(VariableBinding binding, NonTerminalNode initializer,
                                          boolean isConst) {
        if (!binding.array) {
            IrConstant scalarString = null;
            if (initializer.token(STRCON) != null) {
                List<Integer> bytes = stringBytes(initializer.token(STRCON).lexeme());
                scalarString = new IrConstant(binding.elementType,
                        bytes.isEmpty() ? 0 : bytes.get(0));
            }
            IrValue value;
            if (scalarString != null) {
                value = scalarString;
            } else {
                NonTerminalNode expression = initializerExpressions(initializer).get(0);
                value = isConst ? constantValue(expression, binding.elementType) : generateExpression(expression);
            }
            emit(new IrStore(value, binding.address));
            return;
        }

        if (initializer.token(STRCON) != null) {
            List<Integer> bytes = stringBytes(initializer.token(STRCON).lexeme());
            for (int i = 0; i < binding.arrayLength; i++) {
                int value = i < bytes.size() ? bytes.get(i) : 0;
                storeArrayElement(binding, new IrConstant(IrType.I32, i),
                        new IrConstant(binding.elementType, value));
            }
            return;
        }

        List<NonTerminalNode> expressions = initializerExpressions(initializer);
        for (int i = 0; i < binding.arrayLength; i++) {
            IrValue value;
            if (i < expressions.size()) {
                value = isConst ? constantValue(expressions.get(i), binding.elementType)
                        : generateExpression(expressions.get(i));
            } else {
                value = zero(binding.elementType);
            }
            storeArrayElement(binding, new IrConstant(IrType.I32, i), value);
        }
    }

    private List<NonTerminalNode> initializerExpressions(NonTerminalNode initializer) {
        List<NonTerminalNode> result = initializer.children(CONST_EXP);
        if (result.isEmpty()) {
            result = initializer.children(EXP);
        }
        return result;
    }

    private IrConstant constantValue(NonTerminalNode expression, IrType targetType) {
        return new IrConstant(targetType, constantEvaluator.evaluate(expression).value());
    }

    private void generateBlock(NonTerminalNode block) {
        for (NonTerminalNode item : block.children(BLOCK_ITEM)) {
            ensureOpenBlock();
            Node content = item.children().get(0);
            if (((NonTerminalNode) content).type() == DECL) {
                generateDeclaration((NonTerminalNode) content);
            } else {
                generateStatement((NonTerminalNode) content);
            }
        }
    }

    // 语句与控制流
    private void generateStatement(NonTerminalNode statement) {
        ensureOpenBlock();
        if (statement.token(BREAKTK) != null) {
            emit(new IrJump(breakTargets.peek()));
            return;
        }
        if (statement.token(CONTINUETK) != null) {
            emit(new IrJump(continueTargets.peek()));
            return;
        }
        if (statement.token(RETURNTK) != null) {
            List<NonTerminalNode> expressions = statement.children(EXP);
            emit(new IrReturn(expressions.isEmpty() ? null : generateExpression(expressions.get(0))));
            return;
        }
        if (statement.token(PRINTFTK) != null) {
            generatePrintf(statement);
            return;
        }
        if (statement.token(IFTK) != null) {
            generateIf(statement);
            return;
        }
        if (statement.token(WHILETK) != null) {
            generateWhile(statement);
            return;
        }
        if (statement.token(SWITCHTK) != null) {
            generateSwitch(statement);
            return;
        }
        if (!statement.children(L_VAL).isEmpty()) {
            NonTerminalNode left = statement.children(L_VAL).get(0);
            IrValue address = generateAddress(left);
            IrValue value = generateExpression(statement.children(EXP).get(0));
            emit(new IrStore(value, address));
            return;
        }
        List<NonTerminalNode> blocks = statement.children(BLOCK);
        if (!blocks.isEmpty()) {
            generateBlock(blocks.get(0));
            return;
        }
        List<NonTerminalNode> expressions = statement.children(EXP);
        if (!expressions.isEmpty()) {
            generateExpression(expressions.get(0));
        }
    }

    private void generateIf(NonTerminalNode statement) {
        IrBasicBlock thenBlock = newBlock();
        IrBasicBlock elseBlock = statement.token(ELSETK) != null ? newBlock() : null;
        IrBasicBlock mergeBlock = newBlock();
        NonTerminalNode condition = statement.children(COND).get(0);
        generateCondition(condition, thenBlock, elseBlock == null ? mergeBlock : elseBlock);

        List<NonTerminalNode> statements = statement.children(STMT);
        currentBlock = thenBlock;
        generateStatement(statements.get(0));
        terminateWithJump(mergeBlock.label());
        if (elseBlock != null) {
            currentBlock = elseBlock;
            generateStatement(statements.get(1));
            terminateWithJump(mergeBlock.label());
        }
        currentBlock = mergeBlock;
    }

    private void generateWhile(NonTerminalNode statement) {
        IrBasicBlock conditionBlock = newBlock();
        IrBasicBlock bodyBlock = newBlock();
        IrBasicBlock endBlock = newBlock();
        emit(new IrJump(conditionBlock.label()));
        currentBlock = conditionBlock;
        generateCondition(statement.children(COND).get(0), bodyBlock, endBlock);

        currentBlock = bodyBlock;
        breakTargets.push(endBlock.label());
        continueTargets.push(conditionBlock.label());
        generateStatement(statement.children(STMT).get(0));
        continueTargets.pop();
        breakTargets.pop();
        terminateWithJump(conditionBlock.label());
        currentBlock = endBlock;
    }

    private void generateSwitch(NonTerminalNode statement) {
        IrValue switchValue = generateExpression(statement.children(EXP).get(0));
        List<NonTerminalNode> cases = statement.children(CASE_STMT);
        List<IrBasicBlock> bodies = new ArrayList<>();
        IrBasicBlock endBlock = newBlock();
        for (int i = 0; i < cases.size(); i++) {
            bodies.add(newBlock());
        }

        String defaultTarget = endBlock.label();
        for (int i = 0; i < cases.size(); i++) {
            if (cases.get(i).token(DEFAULTTK) != null) {
                defaultTarget = bodies.get(i).label();
            }
        }

        List<Integer> numberedCases = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            if (cases.get(i).token(CASETK) != null) {
                numberedCases.add(i);
            }
        }
        for (int position = 0; position < numberedCases.size(); position++) {
            int caseIndex = numberedCases.get(position);
            NonTerminalNode number = cases.get(caseIndex).children(NUMBER).get(0);
            Constant key = constantEvaluator.evaluate(number);
            IrValue comparison = emitCompare("eq", switchValue,
                    new IrConstant(switchValue.type(), key.value()));
            String falseTarget = position + 1 < numberedCases.size()
                    ? newBlock().label() : defaultTarget;
            emit(new IrBranch(comparison, bodies.get(caseIndex).label(), falseTarget));
            if (position + 1 < numberedCases.size()) {
                currentBlock = currentFunction.basicBlocks().get(
                        currentFunction.basicBlocks().size() - 1);
            }
        }
        terminateWithJump(defaultTarget);

        breakTargets.push(endBlock.label());
        for (int i = 0; i < cases.size(); i++) {
            currentBlock = bodies.get(i);
            for (NonTerminalNode caseStatement : cases.get(i).children(STMT)) {
                generateStatement(caseStatement);
            }
            terminateWithJump(i + 1 < bodies.size() ? bodies.get(i + 1).label() : endBlock.label());
        }
        breakTargets.pop();
        currentBlock = endBlock;
    }

    private void generatePrintf(NonTerminalNode statement) {
        Token formatToken = statement.token(STRCON);
        String format = formatToken.lexeme();
        List<IrValue> arguments = new ArrayList<>();
        for (NonTerminalNode expression : statement.children(EXP)) {
            arguments.add(generateExpression(expression));
        }

        StringBuilder literal = new StringBuilder();
        int argumentIndex = 0;
        for (int i = 1; i < format.length() - 1; i++) {
            char current = format.charAt(i);
            if (current == '%' && i + 1 < format.length() - 1) {
                flushPrintfLiteral(literal);
                char specifier = format.charAt(++i);
                String function = switch (specifier) {
                    case 'd' -> "put_int";
                    case 'c' -> "put_char";
                    case 's' -> "put_string";
                    default -> throw new IllegalArgumentException("未知 printf 格式 %" + specifier);
                };
                emitCall(runtimeFunctions.get(function), List.of(arguments.get(argumentIndex++)));
            } else if (current == '\\' && i + 1 < format.length() - 1
                    && format.charAt(i + 1) == 'n') {
                literal.append('\n');
                i++;
            } else {
                literal.append(current);
            }
        }
        flushPrintfLiteral(literal);
    }

    private void flushPrintfLiteral(StringBuilder literal) {
        if (literal.isEmpty()) {
            return;
        }
        List<IrConstant> bytes = new ArrayList<>();
        for (int i = 0; i < literal.length(); i++) {
            bytes.add(new IrConstant(IrType.I8, literal.charAt(i)));
        }
        bytes.add(zero(IrType.I8));
        IrGlobalVariable string = new IrGlobalVariable(freshGlobalName("__str_" + stringCounter++),
                IrType.arrayOf(IrType.I8, bytes.size()), bytes, true);
        module.addGlobal(string);
        IrValue address = emitGep(string.valueType(), string,
                List.of(zero(IrType.I32), zero(IrType.I32)), IrType.I8);
        emitCall(runtimeFunctions.get("put_string"), List.of(address));
        literal.setLength(0);
    }

    // 表达式
    private IrValue generateExpression(NonTerminalNode expression) {
        return switch (expression.type()) {
            case EXP, CONST_EXP -> generateExpression(singleNonTerminal(expression));
            case ADD_EXP, MUL_EXP, REL_EXP, EQ_EXP -> generateBinary(expression);
            case UNARY_EXP -> generateUnary(expression);
            case PRIMARY_EXP -> generatePrimary(expression);
            case L_VAL -> generateLValue(expression);
            case NUMBER -> constantValue(expression,
                    semantic.typeOf(expression) == ValueType.INT ? IrType.I32 : IrType.I8);
            case L_OR_EXP, L_AND_EXP -> materializeLogical(expression);
            default -> throw unsupported(expression);
        };
    }

    private IrValue generateBinary(NonTerminalNode expression) {
        List<Node> children = expression.children();
        if (children.size() == 1) {
            return generateExpression((NonTerminalNode) children.get(0));
        }
        IrValue left = generateExpression((NonTerminalNode) children.get(0));
        Token operator = ((TerminalNode) children.get(1)).token();
        IrValue right = generateExpression((NonTerminalNode) children.get(2));
        return switch (operator.type()) {
            case PLUS -> emitBinary("add", left, right);
            case MINU -> emitBinary("sub", left, right);
            case MULT -> emitBinary("mul", left, right);
            case DIV -> emitBinary(left.type() == IrType.I8 ? "udiv" : "sdiv", left, right);
            case MOD -> emitBinary(left.type() == IrType.I8 ? "urem" : "srem", left, right);
            case LSS -> emitIntegerCompare(left.type() == IrType.I8 ? "ult" : "slt", left, right);
            case GRE -> emitIntegerCompare(left.type() == IrType.I8 ? "ugt" : "sgt", left, right);
            case LEQ -> emitIntegerCompare(left.type() == IrType.I8 ? "ule" : "sle", left, right);
            case GEQ -> emitIntegerCompare(left.type() == IrType.I8 ? "uge" : "sge", left, right);
            case EQL -> emitIntegerCompare("eq", left, right);
            case NEQ -> emitIntegerCompare("ne", left, right);
            default -> throw new IllegalArgumentException("未知运算符 " + operator.lexeme());
        };
    }

    private IrValue generateUnary(NonTerminalNode expression) {
        List<Node> children = expression.children();
        if (expression.token(IDENFR) != null) {
            return generateCall(expression);
        } // func call
        if (children.size() >= 4 && children.get(1) instanceof NonTerminalNode target
                && target.type() == B_TYPE) {
            IrValue operand = generateExpression((NonTerminalNode) children.get(3));
            IrType targetType = typeFromToken(target.firstToken());
            if (operand.type().equals(targetType)) {
                return operand;
            }
            String opcode = targetType == IrType.I8 ? "trunc" : "zext";
            return emitCast(opcode, operand, targetType);
        } // cast
        if (children.get(0) instanceof NonTerminalNode first && first.type() == UNARY_OP) {
            IrValue operand = generateExpression((NonTerminalNode) children.get(1));
            return switch (first.firstToken().type()) {
                case PLUS -> operand;
                case MINU -> emitBinary("sub", zero(operand.type()), operand);
                case NOT -> {
                    IrValue comparison = emitCompare("eq", operand, zero(operand.type()));
                    yield emitCast("zext", comparison, IrType.I32);
                }
                default -> throw unsupported(expression);
            };
        } // unary exp
        return generateExpression((NonTerminalNode) children.get(0));
    }

    private IrValue generatePrimary(NonTerminalNode expression) {
        if (expression.token(LPARENT) != null) {
            return generateExpression(expression.children(EXP).get(0));
        } // rec parent
        return generateExpression((NonTerminalNode) expression.children().get(0));
    }

    private IrValue generateCall(NonTerminalNode expression) {
        Symbol.Function symbol = semantic.callTargetOf(expression);
        FunctionInfo function = functionInfos.get(symbol);
        List<IrValue> arguments = new ArrayList<>();
        List<NonTerminalNode> argumentLists = expression.children(FUNC_R_PARAMS);
        if (!argumentLists.isEmpty()) {
            for (NonTerminalNode argument : argumentLists.get(0).children(EXP)) {
                arguments.add(generateExpression(argument));
            }
        }
        return emitCall(function, arguments);
    }

    private IrValue generateLValue(NonTerminalNode lValue) {
        VariableBinding binding = binding(lValue);
        if (binding.array && lValue.token(LBRACK) == null) {
            return decayArray(binding);
        }
        IrValue address = generateAddress(lValue);
        return emitLoad(binding.elementType, address);
    }

    private IrValue generateAddress(NonTerminalNode lValue) {
        VariableBinding binding = binding(lValue);
        if (lValue.token(LBRACK) == null) {
            return binding.address;
        }
        IrValue index = generateExpression(lValue.children(EXP).get(0));
        if (binding.arrayParameter) {
            IrValue base = emitLoad(IrType.pointerTo(binding.elementType), binding.address);
            return emitGep(binding.elementType, base, List.of(index), binding.elementType);
        }
        return emitGep(binding.address.type().elementType(), binding.address,
                List.of(zero(IrType.I32), index), binding.elementType);
    }

    private IrValue decayArray(VariableBinding binding) {
        if (binding.arrayParameter) {
            return emitLoad(IrType.pointerTo(binding.elementType), binding.address);
        }
        return emitGep(binding.address.type().elementType(), binding.address,
                List.of(zero(IrType.I32), zero(IrType.I32)), binding.elementType);
    }

    private void storeArrayElement(VariableBinding binding, IrValue index, IrValue value) {
        IrValue address = emitGep(binding.address.type().elementType(), binding.address,
                List.of(zero(IrType.I32), index), binding.elementType);
        emit(new IrStore(value, address));
    }

    private void generateCondition(NonTerminalNode condition,
                                   IrBasicBlock trueBlock, IrBasicBlock falseBlock) {
        if (condition.type() == COND) {
            generateCondition(singleNonTerminal(condition), trueBlock, falseBlock);
            return;
        }
        List<Node> children = condition.children();
        if ((condition.type() == L_OR_EXP || condition.type() == L_AND_EXP)
                && children.size() == 1) {
            generateCondition((NonTerminalNode) children.get(0), trueBlock, falseBlock);
            return;
        }
        if (condition.type() == L_OR_EXP && children.size() > 1) {
            IrBasicBlock rightBlock = newBlock();
            generateCondition((NonTerminalNode) children.get(0), trueBlock, rightBlock);
            currentBlock = rightBlock;
            generateCondition((NonTerminalNode) children.get(2), trueBlock, falseBlock);
            return;
        }
        if (condition.type() == L_AND_EXP && children.size() > 1) {
            IrBasicBlock rightBlock = newBlock();
            generateCondition((NonTerminalNode) children.get(0), rightBlock, falseBlock);
            currentBlock = rightBlock;
            generateCondition((NonTerminalNode) children.get(2), trueBlock, falseBlock);
            return;
        }
        if (condition.type() == UNARY_EXP && !children.isEmpty()
                && children.get(0) instanceof NonTerminalNode first
                && first.type() == UNARY_OP && first.firstToken().type() == NOT) {
            generateCondition((NonTerminalNode) children.get(1), falseBlock, trueBlock);
            return;
        }
        IrValue value = generateExpression(condition);
        IrValue test = value.type() == IrType.I1 ? value
                : emitCompare("ne", value, zero(value.type()));
        emit(new IrBranch(test, trueBlock.label(), falseBlock.label()));
    }

    private IrValue materializeLogical(NonTerminalNode expression) {
        IrRegister address = emitAlloca(IrType.I32);
        IrBasicBlock trueBlock = newBlock();
        IrBasicBlock falseBlock = newBlock();
        IrBasicBlock mergeBlock = newBlock();
        generateCondition(expression, trueBlock, falseBlock);
        currentBlock = trueBlock;
        emit(new IrStore(new IrConstant(IrType.I32, 1), address));
        emit(new IrJump(mergeBlock.label()));
        currentBlock = falseBlock;
        emit(new IrStore(zero(IrType.I32), address));
        emit(new IrJump(mergeBlock.label()));
        currentBlock = mergeBlock;
        return emitLoad(IrType.I32, address);
    }

    // IR 构造工具
    private IrRegister emitAlloca(IrType allocatedType) {
        IrRegister result = newTemporary(IrType.pointerTo(allocatedType));
        emit(new IrAlloca(result, allocatedType));
        return result;
    }

    private IrValue emitLoad(IrType loadedType, IrValue pointer) {
        IrRegister result = newTemporary(loadedType);
        emit(new IrLoad(result, pointer));
        return result;
    }

    private IrValue emitBinary(String opcode, IrValue left, IrValue right) {
        IrRegister result = newTemporary(left.type());
        emit(new IrBinary(result, opcode, left, right));
        return result;
    }

    private IrValue emitCompare(String predicate, IrValue left, IrValue right) {
        IrRegister result = newTemporary(IrType.I1);
        emit(new IrCompare(result, predicate, left, right));
        return result;
    }

    private IrValue emitIntegerCompare(String predicate, IrValue left, IrValue right) {
        IrValue comparison = emitCompare(predicate, left, right);
        return emitCast("zext", comparison, IrType.I32);
    }

    private IrValue emitCast(String opcode, IrValue value, IrType targetType) {
        IrRegister result = newTemporary(targetType);
        emit(new IrCast(result, opcode, value, targetType));
        return result;
    }

    private IrValue emitGep(IrType sourceType, IrValue pointer, List<IrValue> indices,
                            IrType resultElementType) {
        IrRegister result = newTemporary(IrType.pointerTo(resultElementType));
        emit(new IrGep(result, sourceType, pointer, indices));
        return result;
    }

    private IrValue emitCall(FunctionInfo function, List<IrValue> arguments) {
        IrRegister result = function.returnType() == IrType.VOID ? null
                : newTemporary(function.returnType());
        emit(new IrCall(result, function.returnType(), function.targetName(), arguments));
        if (function.runtime()) {
            module.useRuntime(function.targetName());
        }
        return result;
    }

    private IrBasicBlock newBlock() {
        IrBasicBlock block = new IrBasicBlock("b" + labelCounter++);
        currentFunction.addBasicBlock(block);
        return block;
    }

    private IrRegister newTemporary(IrType type) {
        return new IrRegister("_t" + temporaryCounter++, type);
    }

    private void terminateWithJump(String target) {
        if (!currentBlock.isTerminated()) {
            emit(new IrJump(target));
        }
    }

    private void ensureOpenBlock() {
        if (currentBlock.isTerminated()) {
            currentBlock = newBlock();
        }
    }

    private void emit(IrInstruction instruction) {
        currentBlock.addInstruction(instruction);
    }

    private IrConstant zero(IrType type) {
        return new IrConstant(type, 0);
    }

    private IrType typeFromToken(Token token) {
        return switch (token.type()) {
            case CHARTK -> IrType.I8;
            case VOIDTK -> IrType.VOID;
            default -> IrType.I32;
        };
    }

    private NonTerminalNode firstChild(NonTerminalNode node, NonTerminalType first,
                                       NonTerminalType second) {
        List<NonTerminalNode> result = node.children(first);
        if (!result.isEmpty()) {
            return result.get(0);
        }
        result = node.children(second);
        return result.isEmpty() ? null : result.get(0);
    }

    private NonTerminalNode singleNonTerminal(NonTerminalNode node) {
        return (NonTerminalNode) node.children().get(0);
    }

    private VariableBinding binding(NonTerminalNode lValue) {
        Symbol.Variable symbol = semantic.variableOf(lValue);
        VariableBinding binding = variableBindings.get(symbol);
        if (binding == null) {
            throw new IllegalStateException("代码生成时找不到变量 "
                    + lValue.token(IDENFR).lexeme());
        }
        return binding;
    }

    private List<Integer> stringBytes(String lexeme) {
        String value = lexeme.substring(1, lexeme.length() - 1);
        List<Integer> bytes = new ArrayList<>();
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == '\\' && i + 1 < value.length()
                    && value.charAt(i + 1) == 'n') {
                bytes.add((int) '\n');
                i++;
            } else {
                bytes.add((int) value.charAt(i));
            }
        }
        return bytes;
    }

    private String freshGlobalName(String base) {
        String candidate = base;
        while (!usedGlobalNames.add(candidate)) {
            candidate = "_" + candidate;
        }
        return candidate;
    }

    private UnsupportedOperationException unsupported(NonTerminalNode node) {
        return new UnsupportedOperationException("暂不支持生成 " + node.type().getGrammarName());
    }
}
