package opt.ir;

import ir.model.*;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 将 IrMove 定义的常量或别名传播到全部使用点
public final class CopyPropagationPass implements IrPass {

    @Override
    public boolean preservesControlFlow(IrModule before, IrModule after, IrPassContext context) {
        return true;
    }
    @Override
    public String name() {
        return "IR 常量与复制传播";
    }

    @Override
    public IrModule run(IrModule input, IrPassContext context) {
        List<IrFunction> functions = new ArrayList<>();
        boolean moduleChanged = false;
        for (IrFunction function : input.functions()) {
            Map<IrRegister, IrValue> replacements = new HashMap<>();
            for (IrInstruction instruction : IrTransforms.instructionsOf(function)) {
                if (instruction instanceof IrMove move) {
                    replacements.put(move.result(), move.value());
                }
            }
            if (replacements.isEmpty()) {
                functions.add(function);
                continue;
            }
            List<IrBasicBlock> blocks = new ArrayList<>();
            for (IrBasicBlock block : function.basicBlocks()) {
                List<IrInstruction> instructions = new ArrayList<>();
                boolean blockChanged = false;
                for (IrInstruction instruction : block.instructions()) {
                    if (instruction instanceof IrMove) {
                        blockChanged = true;
                        continue;
                    }
                    List<IrValue> inputs = instruction.inputs();
                    List<IrValue> resolved = inputs.stream()
                            .map(value -> resolve(value, replacements)).toList();
                    if (resolved.equals(inputs)) {
                        instructions.add(instruction);
                    } else {
                        instructions.add(instruction.withInputs(resolved));
                        blockChanged = true;
                    }
                }
                blocks.add(blockChanged ? IrTransforms.copyBlock(block, instructions) : block);
            }
            functions.add(IrTransforms.copyFunction(function, blocks));
            moduleChanged = true;
        }
        return moduleChanged ? IrTransforms.copyModule(input, functions) : input;
    }

    private IrValue resolve(IrValue value, Map<IrRegister, IrValue> replacements) {
        IrValue current = value;
        Set<IrRegister> visited = new HashSet<>();
        while (current instanceof IrRegister register && replacements.containsKey(register)) {
            if (!visited.add(register)) {
                throw new IllegalStateException("复制传播出现循环 " + register.name());
            }
            current = replacements.get(register);
        }
        return current;
    }
}
