package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptPass;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 将 IrMove 定义的常量或别名传播到全部使用点
public final class CopyPropagationPass implements OptPass<IrModule> {
    @Override
    public String name() {
        return "IR 常量与复制传播";
    }

    @Override
    public IrModule run(IrModule input, OptConfig config) {
        List<IrFunction> functions = new ArrayList<>();
        for (IrFunction function : input.functions()) {
            Map<IrRegister, IrValue> replacements = new HashMap<>();
            for (IrInstruction instruction : IrTransforms.instructionsOf(function)) {
                if (instruction instanceof IrMove move) {
                    replacements.put(move.result(), move.value());
                }
            }
            List<IrBasicBlock> blocks = new ArrayList<>();
            for (IrBasicBlock block : function.basicBlocks()) {
                List<IrInstruction> instructions = new ArrayList<>();
                for (IrInstruction instruction : block.instructions()) {
                    if (!(instruction instanceof IrMove)) {
                        instructions.add(IrTransforms.mapOperands(instruction,
                                value -> resolve(value, replacements)));
                    }
                }
                blocks.add(IrTransforms.copyBlock(block, instructions));
            }
            functions.add(IrTransforms.copyFunction(function, blocks));
        }
        return IrTransforms.copyModule(input, functions);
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
