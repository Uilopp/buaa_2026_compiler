package opt.mips;

import opt.OptConfig;
import opt.OptPass;
import opt.mips.model.MipsBasicBlock;
import opt.mips.model.MipsFunction;
import opt.mips.model.MipsInstruction;
import opt.mips.model.MipsModule;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// 基本块内缓存虚拟寄存器栈槽；结构中的标签和调用天然构成失效边界
public final class MipsLocalRegisterCachePass implements OptPass<MipsModule> {
    private final Map<String, String> registerToSlot = new HashMap<>();
    private final Map<String, String> slotToRegister = new HashMap<>();

    @Override
    public String name() {
        return "MIPS 基本块寄存器缓存";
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
        clear();
        List<MipsInstruction> result = new ArrayList<>();
        for (MipsInstruction instruction : block.instructions()) {
            String slot = instruction.directWordSlot();
            if (instruction.opcode().equals("lw") && slot != null) {
                String cached = slotToRegister.get(slot);
                if (cached != null) {
                    String destination = instruction.operands().get(0);
                    if (!cached.equals(destination)) {
                        result.add(new MipsInstruction("move", List.of(destination, cached)));
                        invalidate(destination);
                    }
                } else {
                    result.add(instruction);
                    assign(instruction.operands().get(0), slot);
                }
            } else if (instruction.opcode().equals("sw") && slot != null) {
                String source = instruction.operands().get(0);
                if (!source.equals(slotToRegister.get(slot))) {
                    result.add(instruction);
                    assign(source, slot);
                }
            } else {
                result.add(instruction);
                for (String register : instruction.writeRegisters()) {
                    invalidate(register);
                }
                if (instruction.isControlBoundary()) {
                    clear();
                }
            }
        }
        clear();
        return block.withInstructions(result);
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
