package opt.ir;

import ir.model.*;
import opt.ir.support.ControlFlowAnalysis;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 将地址未捕获的标量 alloca 提升为 SSA 值 并在汇合点插入 phi
public final class Mem2RegPass implements IrPass {

    @Override
    public boolean preservesControlFlow(IrModule before, IrModule after, IrPassContext context) {
        return true;
    }
    private int serial;

    @Override
    public String name() {
        return "IR mem2reg 与 phi 构造";
    }

    @Override
    public IrModule run(IrModule input, IrPassContext context) {
        serial = 0;
        List<IrFunction> functions = new ArrayList<>();
        boolean changed = false;
        for (IrFunction function : input.functions()) {
            IrFunction next = promote(function, context);
            changed |= next != function;
            functions.add(next);
        }
        return changed ? IrTransforms.copyModule(input, functions) : input;
    }

    private IrFunction promote(IrFunction function, IrPassContext context) {
        Set<IrRegister> promotable = promotableAllocas(function);
        if (promotable.isEmpty()) {
            return function;
        }
        ControlFlowAnalysis cfg = context.analyses().cfg(function);
        Map<Integer, Map<IrRegister, IrValue>> outStates = new HashMap<>();
        Map<Integer, Map<IrRegister, IrRegister>> phis = new HashMap<>();
        while (true) {
            boolean changed = false;
            for (int block : cfg.reachable()) {
                Map<IrRegister, IrValue> entry = entryState(block, cfg, promotable, outStates, phis);
                Map<IrRegister, IrValue> out = simulate(function.basicBlocks().get(block), entry, promotable);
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
            List<IrInstruction> instructions = new ArrayList<>();
            if (cfg.reachable().contains(block)) {
                Map<IrRegister, IrValue> entry = entryState(block, cfg, promotable, outStates, phis);
                for (IrRegister address : promotable) {
                    IrRegister phi = phis.getOrDefault(block, Map.of()).get(address);
                    if (phi != null) {
                        List<IrPhiOperand> operands = new ArrayList<>();
                        for (int predecessor : cfg.predecessors().get(block)) {
                            if (cfg.reachable().contains(predecessor)) {
                                IrValue value = outStates.getOrDefault(predecessor, Map.of())
                                        .getOrDefault(address, IrConstant.zero(address.type().elementType()));
                                operands.add(new IrPhiOperand(function.basicBlocks().get(predecessor).label(), value));
                            }
                        }
                        instructions.add(simplifyPhi(phi, operands));
                    }
                }
                Map<IrRegister, IrValue> replacements = new HashMap<>();
                for (IrInstruction instruction : source.instructions()) {
                    if (instruction instanceof IrAlloca alloca && promotable.contains(alloca.result())) {
                        continue;
                    }
                    if (instruction instanceof IrLoad load && promotable.contains(load.pointer())) {
                        IrValue value = entry.get(load.pointer());
                        instructions.add(new IrMove(load.result(), value));
                        replacements.put(load.result(), value);
                        continue;
                    }
                    if (instruction instanceof IrStore store && promotable.contains(store.pointer())) {
                        entry.put((IrRegister) store.pointer(), resolve(store.value(), replacements));
                        continue;
                    }
                    instructions.add(instruction);
                }
            } else {
                instructions.addAll(source.instructions());
            }
            blocks.add(IrTransforms.copyBlock(source, instructions));
        }
        return IrTransforms.copyFunction(function, blocks);
    }

    private Map<IrRegister, IrValue> entryState(int block, ControlFlowAnalysis cfg,
                                                Set<IrRegister> promotable,
                                                Map<Integer, Map<IrRegister, IrValue>> outStates,
                                                Map<Integer, Map<IrRegister, IrRegister>> phis) {
        Map<IrRegister, IrValue> result = new HashMap<>();
        for (IrRegister address : promotable) {
            if (block == 0) {
                result.put(address, IrConstant.zero(address.type().elementType()));
                continue;
            }
            IrRegister phi = phis.getOrDefault(block, Map.of()).get(address);
            if (phi != null) {
                result.put(address, phi);
                continue;
            }
            Set<IrValue> values = new HashSet<>();
            for (int predecessor : cfg.predecessors().get(block)) {
                if (!cfg.reachable().contains(predecessor)) {
                    continue;
                }
                IrValue value = outStates.getOrDefault(predecessor, Map.of()).get(address);
                if (value != null) {
                    values.add(value);
                }
            }
            if (values.size() == 1) {
                result.put(address, values.iterator().next());
            } else if (values.size() > 1) {
                IrRegister created = new IrRegister("_phi" + serial++ + "_" + address.name(),
                        address.type().elementType());
                phis.computeIfAbsent(block, key -> new HashMap<>()).put(address, created);
                result.put(address, created);
            } else {
                result.put(address, IrConstant.zero(address.type().elementType()));
            }
        }
        return result;
    }

    private Map<IrRegister, IrValue> simulate(IrBasicBlock block, Map<IrRegister, IrValue> entry,
                                              Set<IrRegister> promotable) {
        Map<IrRegister, IrValue> state = new HashMap<>(entry);
        Map<IrRegister, IrValue> replacements = new HashMap<>();
        for (IrInstruction instruction : block.instructions()) {
            if (instruction instanceof IrLoad load && promotable.contains(load.pointer())) {
                replacements.put(load.result(), state.get(load.pointer()));
            } else if (instruction instanceof IrStore store && promotable.contains(store.pointer())) {
                state.put((IrRegister) store.pointer(), resolve(store.value(), replacements));
            }
        }
        return state;
    }

    private IrValue resolve(IrValue value, Map<IrRegister, IrValue> replacements) {
        IrValue current = value;
        Set<IrRegister> visited = new HashSet<>();
        while (current instanceof IrRegister register && replacements.containsKey(register)
                && visited.add(register)) {
            current = replacements.get(register);
        }
        return current;
    }

    private IrInstruction simplifyPhi(IrRegister result, List<IrPhiOperand> operands) {
        IrValue replacement = null;
        for (IrPhiOperand operand : operands) {
            IrValue value = operand.value();
            if (value.equals(result)) {
                continue;
            }
            if (replacement == null) {
                replacement = value;
            } else if (!replacement.equals(value)) {
                return new IrPhi(result, operands);
            }
        }
        return replacement == null ? new IrPhi(result, operands) : new IrMove(result, replacement);
    }

    private Set<IrRegister> promotableAllocas(IrFunction function) {
        Set<IrRegister> candidates = new LinkedHashSet<>();
        List<IrInstruction> instructions = IrTransforms.instructionsOf(function);
        for (IrInstruction instruction : instructions) {
            if (instruction instanceof IrAlloca alloca && !alloca.allocatedType().isArray()) {
                candidates.add(alloca.result());
            }
        }

        if (candidates.isEmpty()) {
            return candidates;
        }
        Set<IrRegister> escaped = new HashSet<>();
        for (IrInstruction instruction : instructions) {
            for (IrValue value : instruction.inputs()) {
                if (!(value instanceof IrRegister address) || !candidates.contains(address)) {
                    continue;
                }
                if (instruction instanceof IrLoad load && load.pointer().equals(address)) {
                    continue;
                }
                if (instruction instanceof IrStore store && store.pointer().equals(address)
                        && !store.value().equals(address)) {
                    continue;
                }
                escaped.add(address);
            }
        }
        candidates.removeAll(escaped);
        return candidates;
    }

}
