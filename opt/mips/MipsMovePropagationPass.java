package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsBasicBlock;
import opt.mips.model.MipsFunction;
import opt.mips.model.MipsInstruction;
import opt.mips.model.MipsModule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 基本块内寄存器别名传播，删除临时寄存器上的死 move
public final class MipsMovePropagationPass implements OptPass<MipsModule> {
    @Override
    public String name() {
        return "MIPS 寄存器别名传播";
    }

    @Override
    public MipsModule run(MipsModule input, OptConfig config) {
        List<MipsFunction> functions = new ArrayList<>();
        for (MipsFunction function : input.functions()) {
            List<MipsBasicBlock> blocks = new ArrayList<>();
            for (MipsBasicBlock block : function.blocks()) {
                blocks.add(optimizeBlock(block));
            }
            functions.add(function.withBlocks(blocks));
        }
        return input.withFunctions(functions);
    }

    private MipsBasicBlock optimizeBlock(MipsBasicBlock block) {
        List<MipsInstruction> result = new ArrayList<>();
        List<MipsInstruction> segment = new ArrayList<>();
        for (MipsInstruction instruction : block.instructions()) {
            segment.add(instruction);
            if (instruction.isControlBoundary()) {
                result.addAll(optimizeSegment(segment));
                segment.clear();
            }
        }
        result.addAll(optimizeSegment(segment));
        return block.withInstructions(result);
    }

    private List<MipsInstruction> optimizeSegment(List<MipsInstruction> segment) {
        Map<String, String> aliases = new HashMap<>();
        List<MipsInstruction> forwarded = new ArrayList<>();
        for (MipsInstruction instruction : segment) {
            if (instruction.opcode().equals("move")) {
                String source = resolve(instruction.operands().get(1), aliases);
                String destination = instruction.operands().get(0);
                invalidate(destination, aliases);
                if (!destination.equals(source)) {
                    forwarded.add(new MipsInstruction("move", List.of(destination, source)));
                    if (isScratch(destination)) {
                        aliases.put(destination, source);
                    }
                }
                continue;
            }
            MipsInstruction rewritten = rewriteReads(instruction, aliases);
            forwarded.add(rewritten);
            for (String write : rewritten.writeRegisters()) {
                invalidate(write, aliases);
            }
        }
        return removeDeadMoves(forwarded);
    }

    private List<MipsInstruction> removeDeadMoves(List<MipsInstruction> input) {
        List<MipsInstruction> result = new ArrayList<>();
        Set<String> live = new HashSet<>();
        for (int i = input.size() - 1; i >= 0; i--) {
            MipsInstruction instruction = input.get(i);
            if (instruction.opcode().equals("move") && isScratch(instruction.operands().get(0))
                    && !live.contains(instruction.operands().get(0))) {
                continue;
            }
            result.add(instruction);
            instruction.writeRegisters().forEach(live::remove);
            for (String read : instruction.readRegisters()) {
                if (isScratch(read)) {
                    live.add(read);
                }
            }
        }
        Collections.reverse(result);
        return result;
    }

    private MipsInstruction rewriteReads(MipsInstruction instruction, Map<String, String> aliases) {
        MipsInstruction result = instruction;
        for (int index : instruction.readOperandIndices()) {
            String operand = instruction.operands().get(index);
            if (!MipsInstruction.baseRegister(operand).isEmpty()) {
                result = result.withOperand(index, resolveAddress(operand, aliases));
            } else {
                result = result.withOperand(index, resolve(operand, aliases));
            }
        }
        return result;
    }

    private String resolve(String value, Map<String, String> aliases) {
        String current = value;
        Set<String> visited = new HashSet<>();
        while (aliases.containsKey(current) && visited.add(current)) {
            current = aliases.get(current);
        }
        return current;
    }

    private String resolveAddress(String value, Map<String, String> aliases) {
        int left = value.lastIndexOf('(');
        int right = value.lastIndexOf(')');
        if (left < 0 || right != value.length() - 1) {
            return value;
        }
        String base = value.substring(left + 1, right);
        return value.substring(0, left + 1) + resolve(base, aliases) + ")";
    }

    private void invalidate(String register, Map<String, String> aliases) {
        aliases.remove(register);
        aliases.entrySet().removeIf(entry -> entry.getValue().equals(register));
    }

    private boolean isScratch(String register) {
        return register.matches("\\$t[0-2]");
    }
}
