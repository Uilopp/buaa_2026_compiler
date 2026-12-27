package opt.ir.support;

import ir.model.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

// IR 重建与操作数替换工具 Pass 不直接修改原指令列表
public final class IrTransforms {
    private IrTransforms() {
    }

    public static IrInstruction mapOperands(IrInstruction instruction,
                                            Function<IrValue, IrValue> mapper) {
        return instruction.withInputs(instruction.inputs().stream().map(mapper).toList());
    }

    public static IrBasicBlock copyBlock(IrBasicBlock source, List<IrInstruction> instructions) {
        IrBasicBlock result = new IrBasicBlock(source.label());
        for (IrInstruction instruction : instructions) {
            result.addInstruction(instruction);
        }
        return result;
    }

    public static IrFunction copyFunction(IrFunction source, List<IrBasicBlock> blocks) {
        IrFunction result = new IrFunction(source.name(), source.returnType(), source.parameters());
        for (IrBasicBlock block : blocks) {
            result.addBasicBlock(block);
        }
        return result;
    }

    public static IrModule copyModule(IrModule source, List<IrFunction> functions) {
        IrModule result = new IrModule();
        for (IrGlobalVariable global : source.globals()) {
            result.addGlobal(global);
        }
        for (String runtime : source.runtimeFunctions()) {
            result.useRuntime(runtime);
        }
        for (IrFunction function : functions) {
            result.addFunction(function);
        }
        return result;
    }

    public static List<IrInstruction> instructionsOf(IrFunction function) {
        List<IrInstruction> result = new ArrayList<>();
        for (IrBasicBlock block : function.basicBlocks()) {
            result.addAll(block.instructions());
        }
        return result;
    }

    // CFG 改变后同步删除失效的 Phi 前驱
    public static IrFunction repairPhiPredecessors(IrFunction source) {
        List<Set<String>> predecessors = new ArrayList<>();
        Map<String, Integer> indices = new HashMap<>();
        for (int i = 0; i < source.basicBlocks().size(); i++) {
            predecessors.add(new HashSet<>());
            indices.putIfAbsent(source.basicBlocks().get(i).label(), i);
        }
        for (IrBasicBlock block : source.basicBlocks()) {
            if (block.instructions().isEmpty()) {
                continue;
            }
            IrInstruction last = block.instructions().get(block.instructions().size() - 1);
            if (last instanceof IrBranch branch) {
                addPredecessor(indices, predecessors, branch.trueLabel(), block.label());
                addPredecessor(indices, predecessors, branch.falseLabel(), block.label());
            } else if (last instanceof IrJump jump) {
                addPredecessor(indices, predecessors, jump.targetLabel(), block.label());
            }
        }
        List<IrBasicBlock> blocks = new ArrayList<>();
        for (int i = 0; i < source.basicBlocks().size(); i++) {
            IrBasicBlock block = source.basicBlocks().get(i);
            Set<String> blockPredecessors = predecessors.get(i);
            List<IrInstruction> instructions = new ArrayList<>();
            for (IrInstruction instruction : block.instructions()) {
                if (instruction instanceof IrPhi phi) {
                    List<IrPhiOperand> operands = phi.operands().stream()
                            .filter(operand -> blockPredecessors.contains(operand.label()))
                            .toList();
                    instructions.add(new IrPhi(phi.result(), operands));
                } else {
                    instructions.add(instruction);
                }
            }
            blocks.add(copyBlock(block, instructions));
        }
        return copyFunction(source, blocks);
    }

    private static void addPredecessor(Map<String, Integer> indices, List<Set<String>> predecessors,
                                       String target, String predecessor) {
        Integer index = indices.get(target);
        if (index != null) {
            predecessors.get(index).add(predecessor);
        }
    }

    // 只比较基本块顺序和终结边；普通指令改写不影响判断。
    public static boolean sameControlFlow(IrModule before, IrModule after) {
        if (before.functions().size() != after.functions().size()) {
            return false;
        }
        for (int functionIndex = 0; functionIndex < before.functions().size(); functionIndex++) {
            IrFunction left = before.functions().get(functionIndex);
            IrFunction right = after.functions().get(functionIndex);
            if (!left.name().equals(right.name())
                    || left.basicBlocks().size() != right.basicBlocks().size()) {
                return false;
            }
            for (int blockIndex = 0; blockIndex < left.basicBlocks().size(); blockIndex++) {
                IrBasicBlock leftBlock = left.basicBlocks().get(blockIndex);
                IrBasicBlock rightBlock = right.basicBlocks().get(blockIndex);
                if (!leftBlock.label().equals(rightBlock.label())
                        || !sameTerminator(leftBlock, rightBlock)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean sameTerminator(IrBasicBlock left, IrBasicBlock right) {
        IrInstruction a = left.instructions().get(left.instructions().size() - 1);
        IrInstruction b = right.instructions().get(right.instructions().size() - 1);
        if (a instanceof IrBranch leftBranch && b instanceof IrBranch rightBranch) {
            return leftBranch.trueLabel().equals(rightBranch.trueLabel())
                    && leftBranch.falseLabel().equals(rightBranch.falseLabel());
        }
        if (a instanceof IrJump leftJump && b instanceof IrJump rightJump) {
            return leftJump.targetLabel().equals(rightJump.targetLabel());
        }
        return a.getClass().equals(b.getClass());
    }

}
