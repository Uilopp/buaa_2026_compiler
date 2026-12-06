package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsBasicBlock;
import opt.mips.model.MipsFunction;
import opt.mips.model.MipsInstruction;
import opt.mips.model.MipsModule;

import java.util.ArrayList;
import java.util.List;

// 局部窥孔优化，每条规则只检查相邻指令或直接后继标签
public final class MipsPeepholePass implements OptPass<MipsModule> {
    @Override
    public String name() {
        return "MIPS 窥孔优化";
    }

    @Override
    public MipsModule run(MipsModule input, OptConfig config) {
        List<MipsInstruction> prelude = new ArrayList<>(input.prelude());
        String firstFunction = input.functions().isEmpty() ? null : input.functions().get(0).name();
        simplify(prelude, firstFunction);
        List<MipsFunction> functions = new ArrayList<>();
        for (MipsFunction function : input.functions()) {
            functions.add(optimizeFunction(function));
        }
        return new MipsModule(input.dataLines(), prelude, functions);
    }

    private MipsFunction optimizeFunction(MipsFunction function) {
        List<MipsBasicBlock> blocks = function.blocks();
        boolean changed = true;
        int rounds = 0;
        while (changed && rounds++ < 10) {
            changed = false;
            List<MipsBasicBlock> updated = new ArrayList<>();
            for (int i = 0; i < blocks.size(); i++) {
                MipsBasicBlock block = blocks.get(i);
                String nextLabel = i + 1 < blocks.size() ? blocks.get(i + 1).label() : null;
                List<MipsInstruction> instructions = new ArrayList<>(block.instructions());
                changed |= simplify(instructions, nextLabel);
                updated.add(block.withInstructions(instructions));
            }
            blocks = updated;
        }
        return function.withBlocks(blocks);
    }

    private boolean simplify(List<MipsInstruction> instructions, String nextLabel) {
        boolean changed = false;
        for (int i = 0; i < instructions.size(); i++) {
            MipsInstruction instruction = instructions.get(i);
            String op = instruction.opcode();
            List<String> args = instruction.operands();

            if (op.equals("move") && args.get(0).equals(args.get(1))) {
                instructions.remove(i--);
                changed = true;
                continue;
            }
            if ((op.equals("addu") || op.equals("subu")) && args.size() == 3) {
                if (args.get(2).equals("$zero")) {
                    instruction = new MipsInstruction("move", List.of(args.get(0), args.get(1)));
                    instructions.set(i, instruction);
                    changed = true;
                } else if (op.equals("addu") && args.get(1).equals("$zero")) {
                    instruction = new MipsInstruction("move", List.of(args.get(0), args.get(2)));
                    instructions.set(i, instruction);
                    changed = true;
                }
            }
            if (instruction.opcode().equals("sll") && instruction.operands().get(2).equals("0")) {
                instructions.set(i, new MipsInstruction("move",
                        List.of(instruction.operands().get(0), instruction.operands().get(1))));
                changed = true;
                continue;
            }

            if (i + 1 < instructions.size()) {
                MipsInstruction next = instructions.get(i + 1);
                String nextOp = next.opcode();
                if (instruction.opcode().equals("sw") && nextOp.equals("lw")
                        && sameAddress(instruction, next)) {
                    replaceLoadWithMove(instructions, i + 1,
                            instruction.operands().get(0), next.operands().get(0));
                    changed = true;
                    continue;
                }
                if (instruction.opcode().equals("lw") && nextOp.equals("lw")
                        && sameAddress(instruction, next)) {
                    replaceLoadWithMove(instructions, i + 1,
                            instruction.operands().get(0), next.operands().get(0));
                    changed = true;
                    continue;
                }
                if (instruction.opcode().equals("li") && nextOp.equals("li")
                        && instruction.operands().equals(next.operands())) {
                    instructions.remove(i + 1);
                    i--;
                    changed = true;
                    continue;
                }
                if ((instruction.opcode().equals("bne") || instruction.opcode().equals("beq"))
                        && nextOp.equals("j")) {
                    String trueTarget = instruction.operands().get(2);
                    String falseTarget = next.operands().get(0);
                    if (nextLabel != null && nextLabel.equals(falseTarget)) {
                        instructions.remove(i + 1);
                        i--;
                        changed = true;
                        continue;
                    }
                    if (nextLabel != null && nextLabel.equals(trueTarget)) {
                        String inverse = instruction.opcode().equals("bne") ? "beq" : "bne";
                        instructions.set(i, new MipsInstruction(inverse, List.of(
                                instruction.operands().get(0), instruction.operands().get(1), falseTarget)));
                        instructions.remove(i + 1);
                        i--;
                        changed = true;
                        continue;
                    }
                }
            }

            if (instruction.opcode().equals("j")
                    && nextLabel != null && nextLabel.equals(instruction.operands().get(0))) {
                instructions.remove(i--);
                changed = true;
            }
        }
        return changed;
    }

    private void replaceLoadWithMove(List<MipsInstruction> instructions, int index,
                                     String source, String target) {
        if (source.equals(target)) {
            instructions.remove(index);
        } else {
            instructions.set(index, new MipsInstruction("move", List.of(target, source)));
        }
    }

    private boolean sameAddress(MipsInstruction left, MipsInstruction right) {
        String leftAddress = left.directWordSlot();
        return leftAddress != null && leftAddress.equals(right.directWordSlot());
    }
}
