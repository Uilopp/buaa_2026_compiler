package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptPass;
import opt.ir.support.ControlFlowAnalysis;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.List;

// 合并单前驱直线基本块，并同步维护后继 Phi 的边标签
public final class SimplifyCfgPass implements OptPass<IrModule> {
    @Override
    public String name() {
        return "IR 基本块合并与 CFG 化简";
    }

    @Override
    public IrModule run(IrModule input, OptConfig config) {
        List<IrFunction> functions = new ArrayList<>();
        for (IrFunction function : input.functions()) {
            functions.add(simplify(function));
        }
        return IrTransforms.copyModule(input, functions);
    }

    private IrFunction simplify(IrFunction function) {
        List<IrBasicBlock> blocks = new ArrayList<>(function.basicBlocks());
        boolean changed = true;
        while (changed) {
            changed = false;
            IrFunction current = IrTransforms.copyFunction(function, blocks);
            ControlFlowAnalysis cfg = new ControlFlowAnalysis(current);
            for (int sourceIndex = 0; sourceIndex < blocks.size() && !changed; sourceIndex++) {
                IrBasicBlock source = blocks.get(sourceIndex);
                if (!(terminator(source) instanceof IrJump jump)) {
                    continue;
                }
                int targetIndex = indexOf(blocks, jump.targetLabel());
                if (targetIndex <= 0 || targetIndex == sourceIndex
                        || !cfg.reachable().contains(sourceIndex)
                        || !cfg.reachable().contains(targetIndex)) {
                    continue;
                }
                List<Integer> predecessors = cfg.predecessors().get(targetIndex);
                long incoming = predecessors.stream().filter(cfg.reachable()::contains).count();
                if (incoming != 1 || !predecessors.contains(sourceIndex)) {
                    continue;
                }
                blocks = merge(blocks, sourceIndex, targetIndex);
                changed = true;
            }
        }
        return IrTransforms.repairPhiPredecessors(IrTransforms.copyFunction(function, blocks));
    }

    private List<IrBasicBlock> merge(List<IrBasicBlock> input, int sourceIndex, int targetIndex) {
        IrBasicBlock source = input.get(sourceIndex);
        IrBasicBlock target = input.get(targetIndex);
        List<IrInstruction> merged = new ArrayList<>();
        merged.addAll(source.instructions().subList(0, source.instructions().size() - 1));
        for (IrInstruction instruction : target.instructions()) {
            if (instruction instanceof IrPhi phi) {
                IrValue value = null;
                for (IrPhiOperand operand : phi.operands()) {
                    if (operand.label().equals(source.label())) {
                        value = operand.value();
                        break;
                    }
                }
                if (value == null) {
                    throw new IllegalStateException("合并目标 Phi 缺少源边: " + target.label());
                }
                merged.add(new IrMove(phi.result(), value));
            } else {
                merged.add(instruction);
            }
        }

        List<IrBasicBlock> result = new ArrayList<>();
        for (int i = 0; i < input.size(); i++) {
            if (i == targetIndex) {
                continue;
            }
            if (i == sourceIndex) {
                result.add(redirectTerminator(renamePhiPredecessor(
                        IrTransforms.copyBlock(source, merged), target.label(), source.label()),
                        target.label(), source.label()));
            } else {
                result.add(redirectTerminator(renamePhiPredecessor(
                        input.get(i), target.label(), source.label()), target.label(), source.label()));
            }
        }
        return result;
    }

    private IrBasicBlock redirectTerminator(IrBasicBlock block, String oldLabel, String newLabel) {
        List<IrInstruction> instructions = new ArrayList<>(block.instructions());
        if (instructions.isEmpty()) {
            return block;
        }
        int index = instructions.size() - 1;
        IrInstruction last = instructions.get(index);
        if (last instanceof IrJump jump && jump.targetLabel().equals(oldLabel)) {
            instructions.set(index, new IrJump(newLabel));
        } else if (last instanceof IrBranch branch) {
            String trueLabel = branch.trueLabel().equals(oldLabel) ? newLabel : branch.trueLabel();
            String falseLabel = branch.falseLabel().equals(oldLabel) ? newLabel : branch.falseLabel();
            if (!trueLabel.equals(branch.trueLabel()) || !falseLabel.equals(branch.falseLabel())) {
                instructions.set(index, new IrBranch(branch.condition(), trueLabel, falseLabel));
            }
        }
        return IrTransforms.copyBlock(block, instructions);
    }

    private IrBasicBlock renamePhiPredecessor(IrBasicBlock block, String oldLabel, String newLabel) {
        List<IrInstruction> instructions = new ArrayList<>();
        for (IrInstruction instruction : block.instructions()) {
            if (instruction instanceof IrPhi phi) {
                List<IrPhiOperand> operands = new ArrayList<>();
                for (IrPhiOperand operand : phi.operands()) {
                    operands.add(new IrPhiOperand(
                            operand.label().equals(oldLabel) ? newLabel : operand.label(), operand.value()));
                }
                instructions.add(new IrPhi(phi.result(), operands));
            } else {
                instructions.add(instruction);
            }
        }
        return IrTransforms.copyBlock(block, instructions);
    }

    private IrInstruction terminator(IrBasicBlock block) {
        return block.instructions().isEmpty() ? null
                : block.instructions().get(block.instructions().size() - 1);
    }

    private int indexOf(List<IrBasicBlock> blocks, String label) {
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i).label().equals(label)) {
                return i;
            }
        }
        return -1;
    }
}
