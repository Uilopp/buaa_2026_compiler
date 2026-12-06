package opt.ir;

import ir.model.*;
import opt.OptConfig;
import opt.OptPass;
import opt.ir.support.IrTransforms;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 为重复出现的常量实参签名生成专用函数，并同步改写普通调用与递归调用
public final class FunctionSpecializationPass implements OptPass<IrModule> {
    private static final int MAX_SPECIALIZATIONS = 8;
    private static final int MAX_PER_FUNCTION = 2;

    private record Signature(String functionName, List<Integer> constants) {
    }

    private record Specialization(Signature signature, String name) {
    }

    @Override
    public String name() {
        return "IR 常量实参函数特化";
    }

    @Override
    public IrModule run(IrModule input, OptConfig config) {
        Map<String, IrFunction> definitions = new HashMap<>();
        for (IrFunction function : input.functions()) {
            definitions.put(function.name(), function);
        }
        Map<Signature, Integer> counts = new HashMap<>();
        for (IrFunction caller : input.functions()) {
            for (IrInstruction instruction : IrTransforms.instructionsOf(caller)) {
                if (instruction instanceof IrCall call && definitions.containsKey(call.functionName())
                        && !caller.name().equals(call.functionName())) {
                    Signature signature = signature(call);
                    if (signature.constants().stream().anyMatch(value -> value != null)) {
                        counts.merge(signature, 1, Integer::sum);
                    }
                }
            }
        }
        List<Signature> candidates = new ArrayList<>(counts.keySet());
        candidates.removeIf(signature -> counts.get(signature) < 2);
        candidates.sort(Comparator.<Signature>comparingInt(counts::get).reversed()
                .thenComparing(Signature::functionName)
                .thenComparing(signature -> signature.constants().toString()));
        Map<Signature, Specialization> specializations = new LinkedHashMap<>();
        Map<String, Integer> perFunction = new HashMap<>();
        for (Signature signature : candidates) {
            if (specializations.size() >= MAX_SPECIALIZATIONS
                    || perFunction.getOrDefault(signature.functionName(), 0) >= MAX_PER_FUNCTION) {
                continue;
            }
            String name = "_spec" + specializations.size() + "_" + signature.functionName();
            specializations.put(signature, new Specialization(signature, name));
            perFunction.merge(signature.functionName(), 1, Integer::sum);
        }
        if (specializations.isEmpty()) {
            return input;
        }

        List<IrFunction> functions = new ArrayList<>();
        for (IrFunction function : input.functions()) {
            functions.add(function);
        }
        for (Specialization specialization : specializations.values()) {
            functions.add(specialize(definitions.get(specialization.signature().functionName()),
                    specialization));
        }
        List<IrFunction> rewritten = new ArrayList<>();
        for (IrFunction function : functions) {
            rewritten.add(rewriteCalls(function, definitions, specializations));
        }
        return IrTransforms.copyModule(input, rewritten);
    }

    private IrFunction specialize(IrFunction original, Specialization specialization) {
        List<Integer> constants = specialization.signature().constants();
        List<IrRegister> parameters = new ArrayList<>();
        Map<IrRegister, IrValue> replacements = new HashMap<>();
        for (int i = 0; i < original.parameters().size(); i++) {
            IrRegister parameter = original.parameters().get(i);
            Integer constant = constants.get(i);
            if (constant == null) {
                parameters.add(parameter);
            } else {
                replacements.put(parameter, new IrConstant(parameter.type(), constant));
            }
        }
        IrFunction result = new IrFunction(specialization.name(), original.returnType(), parameters);
        for (IrBasicBlock block : original.basicBlocks()) {
            List<IrInstruction> instructions = new ArrayList<>();
            for (IrInstruction instruction : block.instructions()) {
                instructions.add(IrTransforms.mapOperands(instruction,
                        value -> value instanceof IrRegister register
                                ? replacements.getOrDefault(register, value) : value));
            }
            result.addBasicBlock(IrTransforms.copyBlock(block, instructions));
        }
        return result;
    }

    private IrFunction rewriteCalls(IrFunction function, Map<String, IrFunction> definitions,
                                    Map<Signature, Specialization> specializations) {
        List<IrBasicBlock> blocks = new ArrayList<>();
        for (IrBasicBlock block : function.basicBlocks()) {
            List<IrInstruction> instructions = new ArrayList<>();
            for (IrInstruction instruction : block.instructions()) {
                if (instruction instanceof IrCall call && definitions.containsKey(call.functionName())) {
                    Specialization specialization = specializations.get(signature(call));
                    if (specialization != null) {
                        List<IrValue> arguments = new ArrayList<>();
                        List<Integer> constants = specialization.signature().constants();
                        for (int i = 0; i < call.arguments().size(); i++) {
                            if (constants.get(i) == null) {
                                arguments.add(call.arguments().get(i));
                            }
                        }
                        instructions.add(new IrCall(call.result(), call.returnType(),
                                specialization.name(), arguments));
                        continue;
                    }
                }
                instructions.add(instruction);
            }
            blocks.add(IrTransforms.copyBlock(block, instructions));
        }
        return IrTransforms.copyFunction(function, blocks);
    }

    private Signature signature(IrCall call) {
        return new Signature(call.functionName(), call.arguments().stream()
                .map(value -> value instanceof IrConstant constant ? constant.value() : null).toList());
    }
}
