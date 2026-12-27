package opt.mips;

import backend.mips.model.*;
import opt.OptPass;

import java.util.ArrayList;
import java.util.List;

// 局部窥孔优化，每条规则只检查相邻指令或直接后继标签。
public final class MipsPeepholePass implements OptPass<MipsModule, MipsPassContext> {
    @Override
    public String name() {
        return "MIPS 窥孔优化";
    }

    @Override
    public MipsModule run(MipsModule input, MipsPassContext context) {
        List<MipsInstruction> prelude = new ArrayList<>(input.prelude());
        String firstFunction = input.functions().isEmpty() ? null : input.functions().get(0).name();
        boolean changed = simplify(prelude, firstFunction);
        List<MipsFunction> functions = new ArrayList<>();
        for (MipsFunction function : input.functions()) {
            MipsFunction next = optimizeFunction(function);
            changed |= next != function;
            functions.add(next);
        }
        return changed ? new MipsModule(input.data(), prelude, functions) : input;
    }

    private MipsFunction optimizeFunction(MipsFunction function) {
        List<MipsBasicBlock> blocks = function.blocks();
        boolean changed = true;
        boolean changedAny = false;
        int rounds = 0;
        while (changed && rounds++ < 10) {
            changed = false;
            List<MipsBasicBlock> updated = new ArrayList<>();
            for (int i = 0; i < blocks.size(); i++) {
                MipsBasicBlock block = blocks.get(i);
                String nextLabel = i + 1 < blocks.size() ? blocks.get(i + 1).label() : null;
                List<MipsInstruction> instructions = new ArrayList<>(block.instructions());
                if (simplify(instructions, nextLabel)) {
                    updated.add(block.withInstructions(instructions));
                    changed = true;
                } else {
                    updated.add(block);
                }
            }
            if (changed) {
                blocks = updated;
                changedAny = true;
            }
        }
        return changedAny ? function.withBlocks(blocks) : function;
    }

    private boolean simplify(List<MipsInstruction> instructions, String nextLabel) {
        boolean changed = false;
        for (int i = 0; i < instructions.size(); i++) {
            MipsInstruction instruction = instructions.get(i);
            MipsOpcode op = instruction.opcode();
            List<MipsOperand> args = instruction.operands();

            if (op == MipsOpcode.MOVE && args.get(0).equals(args.get(1))) {
                instructions.remove(i--);
                changed = true;
                continue;
            }
            if ((op == MipsOpcode.ADDU || op == MipsOpcode.SUBU) && args.size() == 3) {
                if (args.get(2).equals(Reg.ZERO)) {
                    instruction = MipsInstruction.of(MipsOpcode.MOVE, args.get(0), args.get(1));
                    instructions.set(i, instruction);
                    changed = true;
                } else if (op == MipsOpcode.ADDU && args.get(1).equals(Reg.ZERO)) {
                    instruction = MipsInstruction.of(MipsOpcode.MOVE, args.get(0), args.get(2));
                    instructions.set(i, instruction);
                    changed = true;
                }
            }
            if (instruction.opcode() == MipsOpcode.SLL && instruction.imm(2).value() == 0) {
                instructions.set(i, MipsInstruction.of(MipsOpcode.MOVE,
                        instruction.reg(0), instruction.reg(1)));
                changed = true;
                continue;
            }

            if (i + 1 < instructions.size()) {
                MipsInstruction next = instructions.get(i + 1);
                MipsOpcode nextOp = next.opcode();
                if (instruction.opcode() == MipsOpcode.SW && nextOp == MipsOpcode.LW
                        && sameAddress(instruction, next)) {
                    replaceLoadWithMove(instructions, i + 1, instruction.reg(0), next.reg(0));
                    changed = true;
                    continue;
                }
                if (instruction.opcode() == MipsOpcode.LW && nextOp == MipsOpcode.LW
                        && sameAddress(instruction, next)) {
                    replaceLoadWithMove(instructions, i + 1, instruction.reg(0), next.reg(0));
                    changed = true;
                    continue;
                }
                if (instruction.opcode() == MipsOpcode.LI && nextOp == MipsOpcode.LI
                        && instruction.operands().equals(next.operands())) {
                    instructions.remove(i + 1);
                    i--;
                    changed = true;
                    continue;
                }
                if (instruction.isBranch() && nextOp == MipsOpcode.J) {
                    LabelRef trueTarget = instruction.label(2);
                    LabelRef falseTarget = next.label(0);
                    if (nextLabel != null && nextLabel.equals(falseTarget.name())) {
                        instructions.remove(i + 1);
                        i--;
                        changed = true;
                        continue;
                    }
                    if (nextLabel != null && nextLabel.equals(trueTarget.name())) {
                        MipsOpcode inverse = instruction.opcode() == MipsOpcode.BNE
                                ? MipsOpcode.BEQ : MipsOpcode.BNE;
                        instructions.set(i, MipsInstruction.of(inverse,
                                instruction.reg(0), instruction.reg(1), falseTarget));
                        instructions.remove(i + 1);
                        i--;
                        changed = true;
                        continue;
                    }
                }
            }

            if (instruction.opcode() == MipsOpcode.J && nextLabel != null
                    && nextLabel.equals(instruction.label(0).name())) {
                instructions.remove(i--);
                changed = true;
            }
        }
        return changed;
    }

    private void replaceLoadWithMove(List<MipsInstruction> instructions, int index,
                                     Reg source, Reg target) {
        if (source.equals(target)) {
            instructions.remove(index);
        } else {
            instructions.set(index, MipsInstruction.of(MipsOpcode.MOVE, target, source));
        }
    }

    private boolean sameAddress(MipsInstruction left, MipsInstruction right) {
        StackSlot leftAddress = left.directWordSlot();
        return leftAddress != null && leftAddress.equals(right.directWordSlot());
    }
}
