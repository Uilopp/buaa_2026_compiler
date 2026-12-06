package opt.ir.support;

import ir.model.IrFunction;
import ir.model.IrInstruction;
import ir.model.IrRegister;
import ir.model.IrValue;

import java.util.List;
import java.util.Map;

// 函数级定义与使用索引；Phi 的输入也计入普通使用集合
public final class DefUseAnalysis {
    private final Map<IrRegister, IrInstruction> definitions;
    private final Map<IrRegister, List<IrInstruction>> uses;

    public DefUseAnalysis(IrFunction function) {
        java.util.HashMap<IrRegister, IrInstruction> definitions = new java.util.HashMap<>();
        java.util.HashMap<IrRegister, List<IrInstruction>> uses = new java.util.HashMap<>();
        for (IrRegister parameter : function.parameters()) {
            definitions.put(parameter, null);
        }
        List<IrInstruction> flatInstructions = IrTransforms.instructionsOf(function);
        for (IrInstruction instruction : flatInstructions) {
            instruction.definition().ifPresent(register -> definitions.put(register, instruction));
        }
        for (IrInstruction instruction : flatInstructions) {
            for (IrValue input : instruction.inputs()) {
                if (input instanceof IrRegister register) {
                    uses.computeIfAbsent(register, key -> new java.util.ArrayList<>()).add(instruction);
                }
            }
        }
        this.definitions = java.util.Collections.unmodifiableMap(definitions);
        java.util.HashMap<IrRegister, List<IrInstruction>> immutableUses = new java.util.HashMap<>();
        uses.forEach((register, instructions) -> immutableUses.put(register, List.copyOf(instructions)));
        this.uses = java.util.Collections.unmodifiableMap(immutableUses);
    }

    public IrInstruction definitionOf(IrRegister register) {
        return definitions.get(register);
    }

    public List<IrInstruction> usesOf(IrRegister register) {
        return uses.getOrDefault(register, List.of());
    }

    public boolean isUsed(IrRegister register) {
        return uses.containsKey(register);
    }
}
