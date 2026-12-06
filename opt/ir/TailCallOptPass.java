package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptPass;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// 直接尾递归复用当前栈帧 跳过重复的参数入口设置
public final class TailCallOptPass implements OptPass<IrModule> {
    @Override
    public String name() {
        return "IR 直接尾递归优化";
    }

    @Override
    public IrModule run(IrModule input, OptConfig config) {
        List<IrFunction> functions = new ArrayList<>();
        for (IrFunction function : input.functions()) {
            functions.add(optimize(function));
        }
        return IrTransforms.copyModule(input, functions);
    }

    private IrFunction optimize(IrFunction function) {
        if (function.basicBlocks().isEmpty() || !containsTailCall(function)) {
            return function;
        }
        IrBasicBlock entry = function.basicBlocks().get(0);
        int parameterInstructions = function.parameters().size() * 2;
        if (entry.instructions().size() < parameterInstructions) {
            return function;
        }
        Map<Integer, IrRegister> parameterAddresses = new HashMap<>();
        for (int i = 0; i < function.parameters().size(); i++) {
            if (!(entry.instructions().get(i * 2) instanceof IrAlloca alloca)
                    || !(entry.instructions().get(i * 2 + 1) instanceof IrStore store)
                    || !store.value().equals(function.parameters().get(i))) {
                return function;
            }
            parameterAddresses.put(i, alloca.result());
        }

        String tailLabel = "tail_entry";
        List<IrBasicBlock> blocks = new ArrayList<>();
        IrBasicBlock prologue = new IrBasicBlock(entry.label());
        for (int i = 0; i < parameterInstructions; i++) {
            prologue.addInstruction(entry.instructions().get(i));
        }
        prologue.addInstruction(new IrJump(tailLabel));
        blocks.add(prologue);

        IrBasicBlock tailEntry = new IrBasicBlock(tailLabel);
        for (int i = parameterInstructions; i < entry.instructions().size(); i++) {
            tailEntry.addInstruction(entry.instructions().get(i));
        }
        blocks.add(tailEntry);
        for (int i = 1; i < function.basicBlocks().size(); i++) {
            blocks.add(function.basicBlocks().get(i));
        }
        for (int i = 0; i < blocks.size(); i++) {
            blocks.set(i, rewriteTailCalls(blocks.get(i), function.name(), parameterAddresses, tailLabel));
        }
        return IrTransforms.copyFunction(function, blocks);
    }

    private boolean containsTailCall(IrFunction function) {
        for (IrBasicBlock block : function.basicBlocks()) {
            for (int i = 0; i + 1 < block.instructions().size(); i++) {
                if (isTailCall(block.instructions().get(i), block.instructions().get(i + 1),
                        function.name())) {
                    return true;
                }
            }
        }
        return false;
    }

    private IrBasicBlock rewriteTailCalls(IrBasicBlock block, String functionName,
                                          Map<Integer, IrRegister> parameterAddresses, String tailLabel) {
        List<IrInstruction> instructions = new ArrayList<>();
        for (int i = 0; i < block.instructions().size(); i++) {
            IrInstruction current = block.instructions().get(i);
            if (i + 1 < block.instructions().size()
                    && isTailCall(current, block.instructions().get(i + 1), functionName)) {
                IrCall call = (IrCall) current;
                List<IrRegister> savedAddresses = new ArrayList<>();
                for (int argument = 0; argument < call.arguments().size(); argument++) {
                    IrRegister saved = new IrRegister("_tail_" + block.label() + "_arg" + argument,
                            IrType.pointerTo(call.arguments().get(argument).type()));
                    savedAddresses.add(saved);
                    instructions.add(new IrAlloca(saved, call.arguments().get(argument).type()));
                    instructions.add(new IrStore(call.arguments().get(argument), saved));
                }
                for (int argument = 0; argument < call.arguments().size(); argument++) {
                    IrRegister value = new IrRegister("_tail_" + block.label() + "_value" + argument,
                            call.arguments().get(argument).type());
                    instructions.add(new IrLoad(value, savedAddresses.get(argument)));
                    instructions.add(new IrStore(value, parameterAddresses.get(argument)));
                }
                instructions.add(new IrJump(tailLabel));
                i++;
            } else {
                instructions.add(current);
            }
        }
        return IrTransforms.copyBlock(block, instructions);
    }

    private boolean isTailCall(IrInstruction candidate, IrInstruction next, String functionName) {
        if (!(candidate instanceof IrCall call) || !call.functionName().equals(functionName)
                || !(next instanceof IrReturn ret)) {
            return false;
        }
        return ret.value() == call.result();
    }
}
