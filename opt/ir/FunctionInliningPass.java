package opt.ir;

import ir.model.*;
import opt.OptPass;
import opt.ir.support.ControlFlowAnalysis;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 小规模非递归函数内联 复制函数体并统一重命名寄存器和基本块
public final class FunctionInliningPass implements OptPass<IrModule, IrPassContext> {
    private static final int MAX_INSTRUCTIONS = 160;
    private static final int MAX_BLOCKS = 16;
    private static final int MAX_ROUNDS = 8;
    private static final int MAX_MODULE_GROWTH = 3;

    private int serial;
    private final Map<String, Integer> instructionCounts = new HashMap<>();

    @Override
    public String name() {
        return "IR 函数内联";
    }

    @Override
    public IrModule run(IrModule input, IrPassContext context) {
        IrModule result = input;
        int originalSize = input.functions().stream().mapToInt(function ->
                IrTransforms.instructionsOf(function).size()).sum();
        serial = 0;
        for (int round = 0; round < MAX_ROUNDS; round++) {
            Map<String, IrFunction> functions = new LinkedHashMap<>();
            for (IrFunction function : result.functions()) {
                functions.put(function.name(), function);
            }
            instructionCounts.clear();
            Set<String> recursive = recursiveFunctions(functions);
            List<IrFunction> newFunctions = new ArrayList<>();
            boolean roundChanged = false;
            for (IrFunction caller : result.functions()) {
                Set<String> loopLabels = new HashSet<>();
                ControlFlowAnalysis cfg = context.analyses().cfg(caller);
                for (ControlFlowAnalysis.Loop loop : cfg.naturalLoops()) {
                    for (int block : loop.blocks()) {
                        loopLabels.add(caller.basicBlocks().get(block).label());
                    }
                }
                List<IrBasicBlock> blocks = new ArrayList<>();
                boolean callerChanged = false;
                for (IrBasicBlock block : caller.basicBlocks()) {
                    List<IrBasicBlock> expanded = inlineBlock(block, functions, recursive,
                            loopLabels.contains(block.label()));
                    callerChanged |= expanded.size() != 1 || expanded.get(0) != block;
                    blocks.addAll(expanded);
                }
                if (callerChanged) {
                    newFunctions.add(IrTransforms.copyFunction(caller, blocks));
                    roundChanged = true;
                } else {
                    newFunctions.add(caller);
                }
            }
            if (!roundChanged) {
                return result;
            }
            IrModule next = IrTransforms.copyModule(result, newFunctions);
            int nextSize = next.functions().stream().mapToInt(function ->
                    IrTransforms.instructionsOf(function).size()).sum();
            if (nextSize > originalSize * MAX_MODULE_GROWTH) {
                return result;
            }
            result = next;
        }
        return result;
    }

    private List<IrBasicBlock> inlineBlock(IrBasicBlock original,
                                           Map<String, IrFunction> functions,
                                           Set<String> recursive, boolean inLoop) {
        List<IrBasicBlock> result = new ArrayList<>();
        String currentLabel = original.label();
        List<IrInstruction> current = original.instructions();
        boolean expanded = false;
        while (true) {
            int callIndex = findInlineCall(current, functions, recursive, inLoop);
            if (callIndex < 0) {
                result.add(expanded
                        ? IrTransforms.copyBlock(new IrBasicBlock(currentLabel), current)
                        : original);
                return result;
            }
            expanded = true;
            IrCall call = (IrCall) current.get(callIndex);
            IrFunction callee = functions.get(call.functionName());
            int id = serial++;
            String afterLabel = newLabel(id, "after");
            IrBasicBlock before = new IrBasicBlock(currentLabel);
            for (int i = 0; i < callIndex; i++) {
                before.addInstruction(current.get(i));
            }
            IrRegister resultAddress = null;
            if (call.result() != null) {
                resultAddress = new IrRegister("_in" + id + "_result",
                        IrType.pointerTo(call.result().type()));
                before.addInstruction(new IrAlloca(resultAddress, call.result().type()));
            }
            Map<IrRegister, IrValue> values = parameterValues(call, callee);
            Map<String, String> labels = new HashMap<>();
            for (IrBasicBlock block : callee.basicBlocks()) {
                labels.put(block.label(), newLabel(id, block.label()));
            }
            before.addInstruction(new IrJump(labels.get(callee.basicBlocks().get(0).label())));
            result.add(before);

            for (IrBasicBlock calleeBlock : callee.basicBlocks()) {
                IrBasicBlock clone = new IrBasicBlock(labels.get(calleeBlock.label()));
                for (IrInstruction instruction : calleeBlock.instructions()) {
                    if (instruction instanceof IrReturn ret) {
                        if (resultAddress != null) {
                            clone.addInstruction(new IrStore(cloneValue(ret.value(), values, id), resultAddress));
                        }
                        clone.addInstruction(new IrJump(afterLabel));
                    } else {
                        clone.addInstruction(cloneInstruction(instruction, values, labels, id));
                    }
                }
                result.add(clone);
            }

            List<IrInstruction> remaining = new ArrayList<>();
            if (call.result() != null) {
                remaining.add(new IrLoad(call.result(), resultAddress));
            }
            remaining.addAll(current.subList(callIndex + 1, current.size()));
            current = remaining;
            currentLabel = afterLabel;
        }
    }

    private IrInstruction cloneInstruction(IrInstruction instruction,
                                           Map<IrRegister, IrValue> values,
                                           Map<String, String> labels, int id) {
        if (instruction instanceof IrAlloca alloca) {
            return new IrAlloca(clonedResult(alloca.result(), values, id), alloca.allocatedType());
        }
        if (instruction instanceof IrLoad load) {
            return new IrLoad(clonedResult(load.result(), values, id),
                    cloneValue(load.pointer(), values, id));
        }
        if (instruction instanceof IrStore store) {
            return new IrStore(cloneValue(store.value(), values, id),
                    cloneValue(store.pointer(), values, id));
        }
        if (instruction instanceof IrBinary binary) {
            return new IrBinary(clonedResult(binary.result(), values, id), binary.opcode(),
                    cloneValue(binary.left(), values, id), cloneValue(binary.right(), values, id));
        }
        if (instruction instanceof IrCompare compare) {
            return new IrCompare(clonedResult(compare.result(), values, id), compare.predicate(),
                    cloneValue(compare.left(), values, id), cloneValue(compare.right(), values, id));
        }
        if (instruction instanceof IrCast cast) {
            return new IrCast(clonedResult(cast.result(), values, id), cast.opcode(),
                    cloneValue(cast.value(), values, id), cast.targetType());
        }
        if (instruction instanceof IrGep gep) {
            List<IrValue> indices = gep.indices().stream().map(value -> cloneValue(value, values, id)).toList();
            return new IrGep(clonedResult(gep.result(), values, id), gep.sourceType(),
                    cloneValue(gep.pointer(), values, id), indices);
        }
        if (instruction instanceof IrCall call) {
            List<IrValue> arguments = call.arguments().stream()
                    .map(value -> cloneValue(value, values, id)).toList();
            IrRegister result = call.result() == null ? null : clonedResult(call.result(), values, id);
            return new IrCall(result, call.returnType(), call.functionName(), arguments);
        }
        if (instruction instanceof IrPhi phi) {
            List<IrPhiOperand> operands = phi.operands().stream()
                    .map(operand -> new IrPhiOperand(labels.get(operand.label()),
                            cloneValue(operand.value(), values, id)))
                    .toList();
            return new IrPhi(clonedResult(phi.result(), values, id), operands);
        }
        if (instruction instanceof IrBranch branch) {
            return new IrBranch(cloneValue(branch.condition(), values, id),
                    labels.get(branch.trueLabel()), labels.get(branch.falseLabel()));
        }
        if (instruction instanceof IrJump jump) {
            return new IrJump(labels.get(jump.targetLabel()));
        }
        if (instruction instanceof IrMove move) {
            return new IrMove(clonedResult(move.result(), values, id), cloneValue(move.value(), values, id));
        }
        return instruction;
    }

    private IrRegister clonedResult(IrRegister result, Map<IrRegister, IrValue> values, int id) {
        return (IrRegister) cloneValue(result, values, id);
    }

    private IrValue cloneValue(IrValue value, Map<IrRegister, IrValue> values, int id) {
        if (!(value instanceof IrRegister register)) {
            return value;
        }
        return values.computeIfAbsent(register,
                key -> new IrRegister("_in" + id + "_" + key.name(), key.type()));
    }

    private Map<IrRegister, IrValue> parameterValues(IrCall call, IrFunction callee) {
        Map<IrRegister, IrValue> values = new HashMap<>();
        for (int i = 0; i < callee.parameters().size(); i++) {
            values.put(callee.parameters().get(i), call.arguments().get(i));
        }
        return values;
    }

    private int findInlineCall(List<IrInstruction> instructions,
                               Map<String, IrFunction> functions, Set<String> recursive,
                               boolean inLoop) {
        for (int i = 0; i < instructions.size(); i++) {
            if (instructions.get(i) instanceof IrCall call) {
                IrFunction callee = functions.get(call.functionName());
                if (callee == null || recursive.contains(callee.name())) {
                    continue;
                }
                int instructionCount = instructionCounts.get(callee.name());
                int blockCount = callee.basicBlocks().size();
                if (instructionCount <= MAX_INSTRUCTIONS && blockCount <= MAX_BLOCKS
                        && (!inLoop || (instructionCount <= 40 && blockCount <= 4))) {
                    return i;
                }
            }
        }
        return -1;
    }

    private Set<String> recursiveFunctions(Map<String, IrFunction> functions) {
        Map<String, List<String>> graph = new HashMap<>();
        for (IrFunction function : functions.values()) {
            List<String> calls = new ArrayList<>();
            List<IrInstruction> instructions = IrTransforms.instructionsOf(function);
            instructionCounts.put(function.name(), instructions.size());
            for (IrInstruction instruction : instructions) {
                if (instruction instanceof IrCall call && functions.containsKey(call.functionName())) {
                    calls.add(call.functionName());
                }
            }
            graph.put(function.name(), calls);
        }
        Set<String> result = new HashSet<>();
        for (String name : functions.keySet()) {
            if (reaches(name, name, graph, new HashSet<>())) {
                result.add(name);
            }
        }
        return result;
    }

    private boolean reaches(String current, String target, Map<String, List<String>> graph,
                            Set<String> visited) {
        for (String next : graph.getOrDefault(current, List.of())) {
            if (next.equals(target) || (visited.add(next) && reaches(next, target, graph, visited))) {
                return true;
            }
        }
        return false;
    }

    private String newLabel(int id, String role) {
        return "in" + id + "_" + role;
    }
}
