package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptPass;
import opt.ir.support.ControlFlowAnalysis;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 全局代码移动 尽早提升可用性 尽晚缩短活跃范围
public final class GlobalCodeMotionPass implements OptPass<IrModule> {
    @Override
    public String name() {
        return "IR 全局代码移动";
    }

    @Override
    public IrModule run(IrModule input, OptConfig config) {
        List<IrFunction> functions = new ArrayList<>();
        for (IrFunction function : input.functions()) {
            functions.add(schedule(function, config));
        }
        return IrTransforms.copyModule(input, functions);
    }

    private IrFunction schedule(IrFunction function, OptConfig config) {
        ControlFlowAnalysis cfg = config.analyses().cfg(function);
        List<IrInstruction> movable = new ArrayList<>();
        Map<IrInstruction, Integer> originalBlocks = new IdentityHashMap<>();
        Map<IrRegister, Integer> definitions = new HashMap<>();
        for (int block = 0; block < function.basicBlocks().size(); block++) {
            for (IrInstruction instruction : function.basicBlocks().get(block).instructions()) {
                if (movable(instruction)) {
                    movable.add(instruction);
                    originalBlocks.put(instruction, block);
                }
                IrRegister result = IrTransforms.resultOf(instruction);
                if (result != null) {
                    definitions.put(result, block);
                }
            }
        }

        // 支配关系不等于基本块文本顺序；调度与重建都必须按支配树先序处理
        List<IrInstruction> scheduled = new ArrayList<>();
        for (int block : preorder(cfg)) {
            for (IrInstruction instruction : function.basicBlocks().get(block).instructions()) {
                if (originalBlocks.containsKey(instruction)) {
                    scheduled.add(instruction);
                }
            }
        }
        for (IrInstruction instruction : movable) {
            if (!scheduled.contains(instruction)) {
                scheduled.add(instruction);
            }
        }
        movable = scheduled;

        Map<Integer, Integer> loopDepths = loopDepths(cfg);
        Map<IrInstruction, Integer> assignment = new IdentityHashMap<>();
        for (int block : preorder(cfg)) {
            for (IrInstruction instruction : movable) {
                if (!originalBlocks.get(instruction).equals(block)) {
                    continue;
                }
                int originalDepth = loopDepths.getOrDefault(block, 0);
                int target = block;
                while (cfg.immediateDominators().get(target) >= 0
                        && loopDepths.getOrDefault(cfg.immediateDominators().get(target), 0) <= originalDepth
                        && operandsDominate(instruction, cfg.immediateDominators().get(target), definitions, cfg)) {
                    target = cfg.immediateDominators().get(target);
                }
                assignment.put(instruction, target);
                IrRegister result = IrTransforms.resultOf(instruction);
                if (result != null) {
                    definitions.put(result, target);
                }
            }
        }
        for (IrInstruction instruction : movable) {
            assignment.putIfAbsent(instruction, originalBlocks.get(instruction));
        }
        IrFunction early = rebuild(function, movable, assignment, cfg);

        ControlFlowAnalysis lateCfg = config.analyses().cfg(early);
        Map<Integer, Integer> lateLoopDepths = loopDepths(lateCfg);
        Map<IrRegister, Integer> lateDefinitions = new HashMap<>();
        Map<IrRegister, Set<Integer>> uses = new HashMap<>();
        for (int block = 0; block < early.basicBlocks().size(); block++) {
            if (!lateCfg.reachable().contains(block)) {
                continue;
            }
            for (IrInstruction instruction : early.basicBlocks().get(block).instructions()) {
                IrRegister result = IrTransforms.resultOf(instruction);
                if (result != null) {
                    lateDefinitions.put(result, block);
                }
                if (instruction instanceof IrPhi phi) {
                    for (IrPhiOperand operand : phi.operands()) {
                        if (operand.value() instanceof IrRegister register) {
                            int predecessor = blockOfLabel(early, operand.label());
                            uses.computeIfAbsent(register, key -> new HashSet<>()).add(predecessor);
                        }
                    }
                } else {
                    final int currentBlock = block;
                    IrTransforms.mapOperands(instruction, value -> {
                        if (value instanceof IrRegister register) {
                            uses.computeIfAbsent(register, key -> new HashSet<>()).add(currentBlock);
                        }
                        return value;
                    });
                }
            }
        }

        Map<IrInstruction, Integer> lateAssignment = new IdentityHashMap<>();
        for (IrInstruction instruction : movable) {
            IrRegister result = IrTransforms.resultOf(instruction);
            Set<Integer> instructionUses = uses.getOrDefault(result, Set.of());
            if (instructionUses.isEmpty()) {
                lateAssignment.put(instruction, assignment.get(instruction));
                continue;
            }
            int target = nearestCommonDominator(instructionUses, lateCfg);
            int earlyBlock = assignment.get(instruction);
            if (target < 0 || !lateCfg.dominators().get(target).contains(earlyBlock)
                    || lateLoopDepths.getOrDefault(target, 0)
                    > lateLoopDepths.getOrDefault(earlyBlock, 0)) {
                lateAssignment.put(instruction, earlyBlock);
                continue;
            }
            if (!operandsDominate(instruction, target, lateDefinitions, lateCfg)) {
                lateAssignment.put(instruction, earlyBlock);
                continue;
            }
            lateAssignment.put(instruction, target);
            lateDefinitions.put(result, target);
        }
        return rebuild(early, movable, lateAssignment, lateCfg);
    }

    private IrFunction rebuild(IrFunction source, List<IrInstruction> movable,
                               Map<IrInstruction, Integer> assignment,
                               ControlFlowAnalysis cfg) {
        Map<IrInstruction, Integer> currentBlocks = new IdentityHashMap<>();
        for (int block = 0; block < source.basicBlocks().size(); block++) {
            for (IrInstruction instruction : source.basicBlocks().get(block).instructions()) {
                if (movable.contains(instruction)) {
                    currentBlocks.put(instruction, block);
                }
            }
        }
        Set<IrInstruction> moving = new HashSet<>();
        for (IrInstruction instruction : movable) {
            if (!assignment.get(instruction).equals(currentBlocks.get(instruction))) {
                moving.add(instruction);
            }
        }
        Map<Integer, List<IrInstruction>> originals = new HashMap<>();
        for (int block = 0; block < source.basicBlocks().size(); block++) {
            List<IrInstruction> instructions = new ArrayList<>();
            for (IrInstruction instruction : source.basicBlocks().get(block).instructions()) {
                if (!moving.contains(instruction)) {
                    instructions.add(instruction);
                }
            }
            originals.put(block, instructions);
        }
        Map<Integer, List<IrInstruction>> inserted = new HashMap<>();
        for (IrInstruction instruction : movable) {
            if (!moving.contains(instruction)) {
                continue;
            }
            int target = assignment.get(instruction);
            List<IrInstruction> instructions = originals.get(target);
            IrInstruction before = firstUseInBlock(IrTransforms.resultOf(instruction), instructions);
            int index = before != null && instructions.contains(before)
                    ? instructions.indexOf(before) : terminatorIndex(instructions);
            instructions.add(index, instruction);
            inserted.put(target, instructions);
        }
        List<IrBasicBlock> blocks = new ArrayList<>();
        for (int block = 0; block < source.basicBlocks().size(); block++) {
            blocks.add(IrTransforms.copyBlock(source.basicBlocks().get(block),
                    inserted.getOrDefault(block, originals.get(block))));
        }
        return IrTransforms.copyFunction(source, blocks);
    }

    private int nearestCommonDominator(Set<Integer> blocks, ControlFlowAnalysis cfg) {
        int result = -1;
        for (int block : blocks) {
            if (result < 0) {
                result = block;
            } else {
                result = commonDominator(result, block, cfg);
            }
        }
        return result;
    }

    private int commonDominator(int left, int right, ControlFlowAnalysis cfg) {
        Set<Integer> ancestors = new HashSet<>();
        for (int current = left; current >= 0; current = cfg.immediateDominators().get(current)) {
            ancestors.add(current);
        }
        for (int current = right; current >= 0; current = cfg.immediateDominators().get(current)) {
            if (ancestors.contains(current)) {
                return current;
            }
        }
        return -1;
    }

    private boolean operandsDominate(IrInstruction instruction, int target,
                                     Map<IrRegister, Integer> definitions,
                                     ControlFlowAnalysis cfg) {
        final boolean[] result = {true};
        IrTransforms.mapOperands(instruction, value -> {
            if (value instanceof IrRegister register) {
                Integer definition = definitions.get(register);
                if (definition == null || !cfg.dominators().get(target).contains(definition)) {
                    result[0] = false;
                }
            }
            return value;
        });
        return result[0];
    }

    private List<Integer> preorder(ControlFlowAnalysis cfg) {
        List<Integer> result = new ArrayList<>();
        if (!cfg.reachable().isEmpty()) {
            addPreorder(0, cfg, result);
        }
        return result;
    }

    private void addPreorder(int block, ControlFlowAnalysis cfg, List<Integer> result) {
        result.add(block);
        for (int child = 0; child < cfg.immediateDominators().size(); child++) {
            if (cfg.immediateDominators().get(child) == block) {
                addPreorder(child, cfg, result);
            }
        }
    }

    private int blockOfLabel(IrFunction function, String label) {
        for (int i = 0; i < function.basicBlocks().size(); i++) {
            if (function.basicBlocks().get(i).label().equals(label)) {
                return i;
            }
        }
        return -1;
    }

    private IrInstruction firstUseInBlock(IrRegister value, List<IrInstruction> instructions) {
        for (IrInstruction instruction : instructions) {
            if (!(instruction instanceof IrPhi) && instruction.inputs().contains(value)) {
                return instruction;
            }
        }
        return null;
    }

    private int terminatorIndex(List<IrInstruction> instructions) {
        if (instructions.isEmpty()) {
            return 0;
        }
        IrInstruction last = instructions.get(instructions.size() - 1);
        return last instanceof IrReturn || last instanceof IrBranch || last instanceof IrJump
                ? instructions.size() - 1 : instructions.size();
    }

    private Map<Integer, Integer> loopDepths(ControlFlowAnalysis cfg) {
        Map<Integer, Integer> result = new HashMap<>();
        for (ControlFlowAnalysis.Loop loop : cfg.naturalLoops()) {
            for (int block : loop.blocks()) {
                result.merge(block, 1, Integer::sum);
            }
        }
        return result;
    }

    private boolean movable(IrInstruction instruction) {
        if (instruction instanceof IrBinary binary) {
            return switch (binary.opcode()) {
                case "add", "sub", "mul", "mulhu", "and", "xor" -> true;
                default -> false;
            };
        }
        return instruction instanceof IrCompare || instruction instanceof IrCast
                || instruction instanceof IrGep;
    }
}
