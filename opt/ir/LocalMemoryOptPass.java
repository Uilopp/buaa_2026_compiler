package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptFlag;
import opt.OptPass;
import opt.ir.support.AliasAnalysis;
import opt.ir.support.FunctionModRefAnalysis;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 基本块内死存储删除、加载转发与重复加载消除；所有失效均经过别名判断
public final class LocalMemoryOptPass implements OptPass<IrModule> {
    @Override
    public String name() {
        return "IR 局部内存优化";
    }

    @Override
    public IrModule run(IrModule input, OptConfig config) {
        FunctionModRefAnalysis modRef = config.enabled(OptFlag.IR_PURE_CALL_OPTIMIZATION)
                ? config.analyses().modRef(input) : null;
        List<IrFunction> functions = new ArrayList<>();
        for (IrFunction function : input.functions()) {
            AliasAnalysis alias = new AliasAnalysis(function);
            List<IrBasicBlock> blocks = new ArrayList<>();
            for (IrBasicBlock block : function.basicBlocks()) {
                List<IrInstruction> withoutDeadStores = eliminateDeadStores(
                        block.instructions(), alias, modRef);
                blocks.add(IrTransforms.copyBlock(block,
                        forwardLoads(withoutDeadStores, alias, modRef)));
            }
            functions.add(IrTransforms.copyFunction(function, blocks));
        }
        return IrTransforms.copyModule(input, functions);
    }

    private List<IrInstruction> eliminateDeadStores(List<IrInstruction> instructions,
                                                     AliasAnalysis alias,
                                                     FunctionModRefAnalysis modRef) {
        Map<IrValue, Integer> lastStores = new HashMap<>();
        Set<Integer> removed = new HashSet<>();
        for (int i = 0; i < instructions.size(); i++) {
            IrInstruction instruction = instructions.get(i);
            if (instruction instanceof IrCall call) {
                if (modRef == null || modRef.mayWrite(call)) {
                    lastStores.clear();
                }
            } else if (instruction instanceof IrLoad load && trackable(load.pointer())) {
                lastStores.keySet().removeIf(pointer -> alias.mayAlias(pointer, load.pointer()));
            } else if (instruction instanceof IrStore store && trackable(store.pointer())) {
                Set<IrValue> aliases = new HashSet<>();
                for (IrValue pointer : lastStores.keySet()) {
                    if (alias.mayAlias(pointer, store.pointer())) {
                        aliases.add(pointer);
                    }
                }
                for (IrValue pointer : aliases) {
                    Integer previous = lastStores.remove(pointer);
                    if (previous != null && pointer.equals(store.pointer())) {
                        removed.add(previous);
                    }
                }
                lastStores.put(store.pointer(), i);
            }
        }
        List<IrInstruction> result = new ArrayList<>();
        for (int i = 0; i < instructions.size(); i++) {
            if (!removed.contains(i)) {
                result.add(instructions.get(i));
            }
        }
        return result;
    }

    private List<IrInstruction> forwardLoads(List<IrInstruction> instructions,
                                              AliasAnalysis alias,
                                              FunctionModRefAnalysis modRef) {
        Map<IrValue, IrValue> memory = new HashMap<>();
        List<IrInstruction> result = new ArrayList<>();
        for (IrInstruction instruction : instructions) {
            if (instruction instanceof IrCall call) {
                result.add(instruction);
                if (modRef == null || modRef.mayWrite(call)) {
                    memory.clear();
                }
            } else if (instruction instanceof IrLoad load && trackable(load.pointer())) {
                IrValue available = memory.get(load.pointer());
                if (available != null) {
                    result.add(new IrMove(load.result(), available));
                } else {
                    result.add(load);
                    memory.put(load.pointer(), load.result());
                }
            } else if (instruction instanceof IrStore store && trackable(store.pointer())) {
                result.add(store);
                memory.keySet().removeIf(pointer -> !pointer.equals(store.pointer())
                        && alias.mayAlias(pointer, store.pointer()));
                memory.put(store.pointer(), store.value());
            } else {
                result.add(instruction);
            }
        }
        return result;
    }

    private boolean trackable(IrValue pointer) {
        return pointer.type().isPointer() && !pointer.type().elementType().isArray();
    }
}
