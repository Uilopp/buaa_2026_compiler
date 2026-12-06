package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptFlag;
import opt.OptPass;
import opt.ir.support.FunctionModRefAnalysis;
import opt.ir.support.IrTransforms;
import opt.ir.support.PureExpressions;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// 基本块内公共子表达式消除 处理纯计算与无副作用函数调用
public final class LocalCsePass implements OptPass<IrModule> {
    @Override
    public String name() {
        return "IR 局部公共子表达式消除";
    }

    @Override
    public IrModule run(IrModule input, OptConfig config) {
        FunctionModRefAnalysis modRef = config.enabled(OptFlag.IR_PURE_CALL_OPTIMIZATION)
                ? config.analyses().modRef(input) : null;
        List<IrFunction> functions = new ArrayList<>();
        for (IrFunction function : input.functions()) {
            List<IrBasicBlock> blocks = new ArrayList<>();
            for (IrBasicBlock block : function.basicBlocks()) {
                Map<PureExpressions.Key, IrRegister> expressions = new HashMap<>();
                List<IrInstruction> instructions = new ArrayList<>();
                for (IrInstruction instruction : block.instructions()) {
                    PureExpressions.Key key = PureExpressions.of(instruction, modRef);
                    if (key == null) {
                        instructions.add(instruction);
                    } else if (expressions.containsKey(key)) {
                        instructions.add(new IrMove(IrTransforms.resultOf(instruction), expressions.get(key)));
                    } else {
                        expressions.put(key, IrTransforms.resultOf(instruction));
                        instructions.add(instruction);
                    }
                }
                blocks.add(IrTransforms.copyBlock(block, instructions));
            }
            functions.add(IrTransforms.copyFunction(function, blocks));
        }
        return IrTransforms.copyModule(input, functions);
    }
}
