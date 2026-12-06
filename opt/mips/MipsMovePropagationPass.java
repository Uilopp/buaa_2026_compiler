package opt.mips;

import backend.mips.model.*;
import opt.OptConfig;
import opt.OptPass;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 基本块内寄存器别名传播，删除临时寄存器上的死 move。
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
        Map<Reg, Reg> aliases = new HashMap<>();
        List<MipsInstruction> forwarded = new ArrayList<>();
        for (MipsInstruction instruction : segment) {
            if (instruction.opcode() == MipsOpcode.MOVE) {
                Reg source = resolve(instruction.reg(1), aliases);
                Reg destination = instruction.reg(0);
                invalidate(destination, aliases);
                if (!destination.equals(source)) {
                    forwarded.add(new MipsInstruction(MipsOpcode.MOVE,
                            List.of(destination, source), instruction.frameRole()));
                    if (isScratch(destination)) {
                        aliases.put(destination, source);
                    }
                }
                continue;
            }
            MipsInstruction rewritten = rewriteReads(instruction, aliases);
            forwarded.add(rewritten);
            for (Reg write : rewritten.writeRegisters()) {
                invalidate(write, aliases);
            }
        }
        return removeDeadMoves(forwarded);
    }

    private List<MipsInstruction> removeDeadMoves(List<MipsInstruction> input) {
        List<MipsInstruction> result = new ArrayList<>();
        Set<Reg> live = new HashSet<>();
        for (int i = input.size() - 1; i >= 0; i--) {
            MipsInstruction instruction = input.get(i);
            if (instruction.opcode() == MipsOpcode.MOVE && isScratch(instruction.reg(0))
                    && !live.contains(instruction.reg(0))) {
                continue;
            }
            result.add(instruction);
            instruction.writeRegisters().forEach(live::remove);
            for (Reg read : instruction.readRegisters()) {
                if (isScratch(read)) {
                    live.add(read);
                }
            }
        }
        Collections.reverse(result);
        return result;
    }

    private MipsInstruction rewriteReads(MipsInstruction instruction, Map<Reg, Reg> aliases) {
        MipsInstruction result = instruction;
        for (int index : instruction.readOperandIndices()) {
            MipsOperand operand = instruction.operand(index);
            if (operand instanceof MemRef memory) {
                result = result.withOperand(index,
                        new MemRef(resolve(memory.base(), aliases), memory.offset()));
            } else if (operand instanceof Reg register) {
                result = result.withOperand(index, resolve(register, aliases));
            }
        }
        return result;
    }

    private Reg resolve(Reg value, Map<Reg, Reg> aliases) {
        Reg current = value;
        Set<Reg> visited = new HashSet<>();
        while (aliases.containsKey(current) && visited.add(current)) {
            current = aliases.get(current);
        }
        return current;
    }

    private void invalidate(Reg register, Map<Reg, Reg> aliases) {
        aliases.remove(register);
        aliases.entrySet().removeIf(entry -> entry.getValue().equals(register));
    }

    private boolean isScratch(Reg register) {
        return register.name().matches("\\$t[0-2]");
    }
}
