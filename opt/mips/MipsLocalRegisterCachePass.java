package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsAssembly;
import opt.mips.model.MipsInstruction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// 基本块内缓存虚拟寄存器栈槽 标签和调用边界全部失效
public final class MipsLocalRegisterCachePass implements OptPass<String> {
    private final Map<String, String> registerToSlot = new HashMap<>();
    private final Map<String, String> slotToRegister = new HashMap<>();

    @Override
    public String name() {
        return "MIPS 基本块寄存器缓存";
    }

    @Override
    public String run(String input, OptConfig config) {
        List<String> result = new ArrayList<>();
        for (String raw : MipsAssembly.lines(input)) {
            if (MipsAssembly.isLabel(raw) || MipsAssembly.isDirective(raw)) {
                clear();
                result.add(raw);
                continue;
            }
            var parsed = MipsInstruction.parse(raw);
            if (parsed.isEmpty()) {
                result.add(raw);
                continue;
            }
            MipsInstruction instruction = parsed.get();
            String slot = instruction.directWordSlot();
            if (instruction.opcode().equals("lw") && slot != null) {
                String cached = slotToRegister.get(slot);
                if (cached != null) {
                    String destination = instruction.operands().get(0);
                    if (!cached.equals(destination)) {
                        result.add(new MipsInstruction("move", List.of(destination, cached)).format());
                        invalidate(destination);
                    }
                } else {
                    result.add(raw);
                    assign(instruction.operands().get(0), slot);
                }
            } else if (instruction.opcode().equals("sw") && slot != null) {
                String source = instruction.operands().get(0);
                if (!source.equals(slotToRegister.get(slot))) {
                    result.add(raw);
                    assign(source, slot);
                }
            } else {
                result.add(raw);
                for (String register : instruction.writeRegisters()) {
                    invalidate(register);
                }
                if (instruction.isControlBoundary()) {
                    clear();
                }
            }
        }
        clear();
        return MipsAssembly.text(result);
    }

    private void assign(String register, String slot) {
        invalidate(register);
        String previous = slotToRegister.get(slot);
        if (previous != null) {
            registerToSlot.remove(previous);
        }
        registerToSlot.put(register, slot);
        slotToRegister.put(slot, register);
    }

    private void invalidate(String register) {
        String oldSlot = registerToSlot.remove(register);
        if (oldSlot != null && register.equals(slotToRegister.get(oldSlot))) {
            slotToRegister.remove(oldSlot);
        }
    }

    private void clear() {
        registerToSlot.clear();
        slotToRegister.clear();
    }
}
