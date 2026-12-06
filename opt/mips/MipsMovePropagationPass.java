package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsAssembly;
import opt.mips.model.MipsInstruction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 基本块内寄存器别名传播 删除临时寄存器上的死 move
public final class MipsMovePropagationPass implements OptPass<String> {
    @Override
    public String name() {
        return "MIPS 寄存器别名传播";
    }

    @Override
    public String run(String input, OptConfig config) {
        List<String> result = new ArrayList<>();
        List<String> segment = new ArrayList<>();
        for (String raw : MipsAssembly.lines(input)) {
            String line = raw.trim();
            if (MipsAssembly.isLabel(line) || MipsAssembly.isDirective(line)) {
                result.addAll(optimizeSegment(segment));
                segment.clear();
                result.add(raw);
                continue;
            }
            segment.add(raw);
            if (MipsInstruction.parse(line).map(MipsInstruction::isControlBoundary).orElse(false)) {
                result.addAll(optimizeSegment(segment));
                segment.clear();
            }
        }
        result.addAll(optimizeSegment(segment));
        return MipsAssembly.text(result);
    }

    private List<String> optimizeSegment(List<String> segment) {
        Map<String, String> aliases = new HashMap<>();
        List<String> forwarded = new ArrayList<>();
        for (String raw : segment) {
            var parsed = MipsInstruction.parse(raw);
            if (parsed.isEmpty()) {
                forwarded.add(raw);
                continue;
            }
            MipsInstruction instruction = parsed.get();
            if (instruction.opcode().equals("move")) {
                String source = resolve(instruction.operands().get(1), aliases);
                String destination = instruction.operands().get(0);
                invalidate(destination, aliases);
                if (!destination.equals(source)) {
                    forwarded.add(new MipsInstruction("move", List.of(destination, source)).format());
                    if (isScratch(destination)) {
                        aliases.put(destination, source);
                    }
                }
                continue;
            }
            MipsInstruction rewritten = rewriteReads(instruction, aliases);
            forwarded.add(rewritten.format());
            for (String write : rewritten.writeRegisters()) {
                invalidate(write, aliases);
            }
        }
        return removeDeadMoves(forwarded);
    }

    private List<String> removeDeadMoves(List<String> input) {
        List<String> result = new ArrayList<>();
        Set<String> live = new HashSet<>();
        for (int i = input.size() - 1; i >= 0; i--) {
            var parsed = MipsInstruction.parse(input.get(i));
            if (parsed.isEmpty()) {
                result.add(0, input.get(i));
                continue;
            }
            MipsInstruction instruction = parsed.get();
            if (instruction.opcode().equals("move") && isScratch(instruction.operands().get(0))
                    && !live.contains(instruction.operands().get(0))) {
                continue;
            }
            result.add(0, input.get(i));
            instruction.writeRegisters().forEach(live::remove);
            for (String read : instruction.readRegisters()) {
                if (isScratch(read)) {
                    live.add(read);
                }
            }
        }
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
