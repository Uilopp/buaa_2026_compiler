package ir;

import ir.model.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 调试阶段的 IR 结构、类型和 SSA 约束检查
public final class IrVerifier {
    private record Definition(int block, int instruction) {
    }

    private IrVerifier() {
    }

    public static void verify(IrModule module) {
        Set<String> names = new HashSet<>();
        for (IrGlobalVariable global : module.globals()) {
            require(names.add(global.name()), "全局符号重名: " + global.name());
        }
        for (IrFunction function : module.functions()) {
            require(names.add(function.name()), "函数与全局符号重名: " + function.name());
            verifyFunction(function);
        }
    }

    private static void verifyFunction(IrFunction function) {
        List<IrBasicBlock> blocks = function.basicBlocks();
        require(!blocks.isEmpty(), "函数没有入口基本块: " + function.name());
        Map<String, Integer> indices = new HashMap<>();
        for (int i = 0; i < blocks.size(); i++) {
            require(indices.put(blocks.get(i).label(), i) == null,
                    "基本块重名: " + function.name() + "::" + blocks.get(i).label());
        }

        Map<IrRegister, Definition> definitions = new HashMap<>();
        for (IrRegister parameter : function.parameters()) {
            require(definitions.put(parameter, new Definition(0, -1)) == null,
                    "参数重名: " + function.name() + "::" + parameter.name());
        }
        List<Set<Integer>> predecessors = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            predecessors.add(new HashSet<>());
        }

        for (int block = 0; block < blocks.size(); block++) {
            List<IrInstruction> instructions = blocks.get(block).instructions();
            require(!instructions.isEmpty(), "空基本块: " + function.name() + "::"
                    + blocks.get(block).label());
            for (int i = 0; i < instructions.size(); i++) {
                IrInstruction instruction = instructions.get(i);
                boolean terminator = instruction.isTerminator();
                require(!terminator || i == instructions.size() - 1,
                        "终结指令后仍有指令: " + location(function, block, instruction));
                require(terminator || i < instructions.size() - 1,
                        "基本块缺少终结指令: " + function.name() + "::" + blocks.get(block).label());
                IrRegister result = resultOf(instruction);
                if (result != null) {
                    require(definitions.put(result, new Definition(block, i)) == null,
                            "SSA 值重复定义: " + function.name() + "::" + result.name());
                }
                verifyTypes(function, instruction);
                if (instruction instanceof IrBranch branch) {
                    addEdge(indices, predecessors, block, branch.trueLabel(), function);
                    addEdge(indices, predecessors, block, branch.falseLabel(), function);
                } else if (instruction instanceof IrJump jump) {
                    addEdge(indices, predecessors, block, jump.targetLabel(), function);
                }
            }
        }

        Set<Integer> reachable = reachableBlocks(blocks, indices);
        List<Set<Integer>> dominators = computeDominators(blocks, predecessors, reachable);
        for (int block = 0; block < blocks.size(); block++) {
            List<IrInstruction> instructions = blocks.get(block).instructions();
            for (int instructionIndex = 0; instructionIndex < instructions.size(); instructionIndex++) {
                IrInstruction instruction = instructions.get(instructionIndex);
                if (instruction instanceof IrPhi phi) {
                    verifyPhi(function, blocks, indices, predecessors, reachable,
                            dominators, definitions, block, phi);
                } else {
                    for (IrValue operand : operandsOf(instruction)) {
                        verifyUse(function, definitions, dominators, reachable,
                                block, instructionIndex, operand);
                    }
                }
            }
        }
    }

    private static void verifyPhi(IrFunction function, List<IrBasicBlock> blocks,
                                  Map<String, Integer> indices, List<Set<Integer>> predecessors,
                                  Set<Integer> reachable, List<Set<Integer>> dominators,
                                  Map<IrRegister, Definition> definitions, int block, IrPhi phi) {
        Set<String> labels = new HashSet<>();
        for (IrPhiOperand operand : phi.operands()) {
            Integer predecessor = indices.get(operand.label());
            require(predecessor != null && predecessors.get(block).contains(predecessor),
                    "Phi 包含非前驱标签: " + location(function, block, phi));
            require(labels.add(operand.label()), "Phi 前驱重复: " + location(function, block, phi));
            require(operand.value().type().equals(phi.result().type()),
                    "Phi 操作数类型不一致: " + location(function, block, phi));
            verifyUse(function, definitions, dominators, reachable, predecessor,
                    blocks.get(predecessor).instructions().size() - 1, operand.value());
        }
        for (int predecessor : predecessors.get(block)) {
            if (reachable.contains(predecessor)) {
                require(labels.contains(blocks.get(predecessor).label()),
                        "Phi 缺少可达前驱: " + location(function, block, phi));
            }
        }
    }

    private static void verifyUse(IrFunction function, Map<IrRegister, Definition> definitions,
                                  List<Set<Integer>> dominators, Set<Integer> reachable,
                                  int useBlock, int useIndex, IrValue value) {
        if (!(value instanceof IrRegister register) || !reachable.contains(useBlock)) {
            return;
        }
        Definition definition = definitions.get(register);
        require(definition != null, "使用未定义寄存器: " + function.name() + "::" + register.name());
        require(dominators.get(useBlock).contains(definition.block()),
                "定义不支配使用: " + function.name() + "::" + register.name());
        if (definition.block() == useBlock) {
            require(definition.instruction() < useIndex,
                    "同一基本块内先使用后定义: " + function.name() + "::" + register.name());
        }
    }

    private static void verifyTypes(IrFunction function, IrInstruction instruction) {
        if (instruction instanceof IrAlloca alloca) {
            require(alloca.result().type().isPointer()
                            && alloca.result().type().elementType().equals(alloca.allocatedType()),
                    "Alloca 类型错误: " + alloca.result().name());
        } else if (instruction instanceof IrLoad load) {
            require(load.pointer().type().isPointer()
                            && load.result().type().equals(load.pointer().type().elementType()),
                    "Load 类型错误: " + load.result().name());
        } else if (instruction instanceof IrStore store) {
            require(store.pointer().type().isPointer()
                            && store.value().type().equals(store.pointer().type().elementType()),
                    "Store 类型错误");
        } else if (instruction instanceof IrBinary binary) {
            require(binary.left().type().equals(binary.right().type())
                            && binary.result().type().equals(binary.left().type()),
                    "二元运算类型错误: " + binary.result().name());
        } else if (instruction instanceof IrCompare compare) {
            require(compare.left().type().equals(compare.right().type())
                            && compare.result().type() == IrType.I1,
                    "比较指令类型错误: " + compare.result().name());
        } else if (instruction instanceof IrCast cast) {
            require(cast.result().type().equals(cast.targetType()),
                    "Cast 结果类型错误: " + cast.result().name());
        } else if (instruction instanceof IrGep gep) {
            require(gep.pointer().type().isPointer() && gep.result().type().isPointer(),
                    "GEP 类型错误: " + gep.result().name());
        } else if (instruction instanceof IrCall call) {
            require((call.result() == null) == (call.returnType() == IrType.VOID),
                    "Call 返回值与结果不匹配: " + call.functionName());
            if (call.result() != null) {
                require(call.result().type().equals(call.returnType()),
                        "Call 结果类型错误: " + call.functionName());
            }
        } else if (instruction instanceof IrMove move) {
            require(move.result().type().equals(move.value().type()),
                    "Move 类型错误: " + move.result().name());
        } else if (instruction instanceof IrBranch branch) {
            require(branch.condition().type() == IrType.I1, "分支条件不是 i1");
        } else if (instruction instanceof IrReturn ret) {
            require(ret.returnType().equals(function.returnType()),
                    "函数返回类型错误: " + function.name());
        }
    }

    private static Set<Integer> reachableBlocks(List<IrBasicBlock> blocks,
                                                Map<String, Integer> indices) {
        Set<Integer> reachable = new HashSet<>();
        Deque<Integer> work = new ArrayDeque<>();
        work.add(0);
        while (!work.isEmpty()) {
            int block = work.remove();
            if (!reachable.add(block)) {
                continue;
            }
            IrInstruction last = blocks.get(block).instructions()
                    .get(blocks.get(block).instructions().size() - 1);
            if (last instanceof IrBranch branch) {
                work.add(indices.get(branch.trueLabel()));
                work.add(indices.get(branch.falseLabel()));
            } else if (last instanceof IrJump jump) {
                work.add(indices.get(jump.targetLabel()));
            }
        }
        return reachable;
    }

    private static List<Set<Integer>> computeDominators(List<IrBasicBlock> blocks,
                                                        List<Set<Integer>> predecessors,
                                                        Set<Integer> reachable) {
        List<Set<Integer>> result = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            result.add(new HashSet<>());
        }
        for (int block : reachable) {
            result.get(block).addAll(block == 0 ? Set.of(0) : reachable);
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int block : reachable) {
                if (block == 0) {
                    continue;
                }
                Set<Integer> next = null;
                for (int predecessor : predecessors.get(block)) {
                    if (!reachable.contains(predecessor)) {
                        continue;
                    }
                    if (next == null) {
                        next = new HashSet<>(result.get(predecessor));
                    } else {
                        next.retainAll(result.get(predecessor));
                    }
                }
                if (next == null) {
                    next = new HashSet<>();
                }
                next.add(block);
                if (!next.equals(result.get(block))) {
                    result.get(block).clear();
                    result.get(block).addAll(next);
                    changed = true;
                }
            }
        }
        return result;
    }

    private static void addEdge(Map<String, Integer> indices, List<Set<Integer>> predecessors,
                                int from, String target, IrFunction function) {
        Integer to = indices.get(target);
        require(to != null, "跳转到不存在的标签: " + function.name() + "::" + target);
        predecessors.get(to).add(from);
    }

    private static IrRegister resultOf(IrInstruction instruction) {
        return instruction.definition().orElse(null);
    }

    private static List<IrValue> operandsOf(IrInstruction instruction) {
        return instruction.inputs();
    }

    private static String location(IrFunction function, int block, IrInstruction instruction) {
        return function.name() + "::" + function.basicBlocks().get(block).label()
                + "::" + instruction.getClass().getSimpleName();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException("IR 校验失败：" + message);
        }
    }
}
