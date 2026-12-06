package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptFlag;
import opt.OptPass;
import opt.ir.support.AliasAnalysis;
import opt.ir.support.ControlFlowAnalysis;
import opt.ir.support.FunctionModRefAnalysis;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// 跨基本块的可用内存值分析：加载复用、存储转发，并在汇合点取必经信息交集
public final class GlobalMemoryOptimizationPass implements OptPass<IrModule> {
    @Override
    public String name() {
        return "IR 全局内存值编号与加载转发";
    }

    @Override
    public IrModule run(IrModule input, OptConfig config) {
        FunctionModRefAnalysis modRef = config.enabled(OptFlag.IR_PURE_CALL_OPTIMIZATION)
                ? config.analyses().modRef(input) : null;
        List<IrFunction> functions = new ArrayList<>();
        for (IrFunction function : input.functions()) {
            functions.add(optimizeFunction(function, modRef));
        }
        return IrTransforms.copyModule(input, functions);
    }

    private IrFunction optimizeFunction(IrFunction function, FunctionModRefAnalysis modRef) {
        ControlFlowAnalysis cfg = new ControlFlowAnalysis(function);
        AliasAnalysis alias = new AliasAnalysis(function);
        Map<Integer, Map<IrValue, IrValue>> outStates = new HashMap<>();
        while (true) {
            boolean changed = false;
            for (int block : cfg.reachable()) {
                Map<IrValue, IrValue> entry = entryState(block, cfg, outStates);
                Map<IrValue, IrValue> out = transfer(function.basicBlocks().get(block).instructions(),
                        entry, alias, modRef);
                if (!out.equals(outStates.get(block))) {
                    outStates.put(block, out);
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }

        List<IrBasicBlock> blocks = new ArrayList<>();
        for (int block = 0; block < function.basicBlocks().size(); block++) {
            IrBasicBlock source = function.basicBlocks().get(block);
            if (!cfg.reachable().contains(block)) {
                blocks.add(IrTransforms.copyBlock(source, source.instructions()));
                continue;
            }
            Map<IrValue, IrValue> state = entryState(block, cfg, outStates);
            List<IrInstruction> instructions = new ArrayList<>();
            for (IrInstruction instruction : source.instructions()) {
                if (instruction instanceof IrLoad load && trackable(load.pointer())) {
                    IrValue available = state.get(load.pointer());
                    if (available != null) {
                        instructions.add(new IrMove(load.result(), available));
                    } else {
                        instructions.add(load);
                        state.put(load.pointer(), load.result());
                    }
                } else {
                    instructions.add(instruction);
                    applyMemoryEffect(instruction, state, alias, modRef);
                }
            }
            blocks.add(IrTransforms.copyBlock(source, instructions));
        }
        return IrTransforms.copyFunction(function, blocks);
    }

    private Map<IrValue, IrValue> entryState(int block, ControlFlowAnalysis cfg,
                                              Map<Integer, Map<IrValue, IrValue>> outStates) {
        Map<IrValue, IrValue> result = new HashMap<>();
        if (block == 0) {
            return result;
        }
        boolean first = true;
        for (int predecessor : cfg.predecessors().get(block)) {
            if (!cfg.reachable().contains(predecessor)) {
                continue;
            }
            Map<IrValue, IrValue> predecessorState = outStates.getOrDefault(predecessor, Map.of());
            if (first) {
                result.putAll(predecessorState);
                first = false;
            } else {
                result.entrySet().removeIf(entry -> !predecessorState.containsKey(entry.getKey())
                        || !predecessorState.get(entry.getKey()).equals(entry.getValue()));
            }
        }
        if (first) {
            result.clear();
        }
        return result;
    }

    private Map<IrValue, IrValue> transfer(List<IrInstruction> instructions,
                                            Map<IrValue, IrValue> entry,
                                            AliasAnalysis alias,
                                            FunctionModRefAnalysis modRef) {
        Map<IrValue, IrValue> state = new HashMap<>(entry);
        for (IrInstruction instruction : instructions) {
            if (instruction instanceof IrLoad load && trackable(load.pointer())) {
                if (!state.containsKey(load.pointer())) {
                    state.put(load.pointer(), load.result());
                }
            } else {
                applyMemoryEffect(instruction, state, alias, modRef);
            }
        }
        return state;
    }

    private void applyMemoryEffect(IrInstruction instruction, Map<IrValue, IrValue> state,
                                   AliasAnalysis alias, FunctionModRefAnalysis modRef) {
        if (instruction instanceof IrCall call) {
            if (modRef == null || modRef.mayWrite(call)) {
                state.clear();
            }
        } else if (instruction instanceof IrStore store && trackable(store.pointer())) {
            state.keySet().removeIf(pointer -> !pointer.equals(store.pointer())
                    && alias.mayAlias(pointer, store.pointer()));
            state.put(store.pointer(), store.value());
        }
    }

    private boolean trackable(IrValue pointer) {
        return pointer.type().isPointer() && !pointer.type().elementType().isArray();
    }
}
