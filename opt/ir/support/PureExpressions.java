package opt.ir.support;

import ir.model.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

// 可用于局部 CSE 和 GVN 的纯表达式键
public final class PureExpressions {
    public record Key(String operation, IrType resultType,
                      List<IrValue> operands, IrType auxiliaryType) {
    }

    private PureExpressions() {
    }

    public static Key of(IrInstruction instruction) {
        return of(instruction, null);
    }

    public static Key of(IrInstruction instruction, FunctionModRefAnalysis modRef) {
        if (instruction instanceof IrCall call && call.result() != null
                && modRef != null && modRef.isReadNone(call)) {
            return new Key("call:" + call.functionName(), call.result().type(),
                    call.arguments(), null);
        }
        if (instruction instanceof IrBinary binary) {
            List<IrValue> operands = new ArrayList<>(List.of(binary.left(), binary.right()));
            if (isCommutative(binary.opcode())) {
                operands.sort(Comparator.comparing(IrValue::reference));
            }
            return new Key("binary:" + binary.opcode(), binary.result().type(),
                    List.copyOf(operands), null);
        }
        if (instruction instanceof IrCompare compare) {
            List<IrValue> operands = new ArrayList<>(List.of(compare.left(), compare.right()));
            if (compare.predicate().equals("eq") || compare.predicate().equals("ne")) {
                operands.sort(Comparator.comparing(IrValue::reference));
            }
            return new Key("compare:" + compare.predicate(), compare.result().type(),
                    List.copyOf(operands), null);
        }
        if (instruction instanceof IrCast cast) {
            return new Key("cast:" + cast.opcode(), cast.result().type(),
                    List.of(cast.value()), cast.targetType());
        }
        if (instruction instanceof IrGep gep) {
            List<IrValue> operands = new ArrayList<>();
            operands.add(gep.pointer());
            operands.addAll(gep.indices());
            return new Key("gep", gep.result().type(), List.copyOf(operands), gep.sourceType());
        }
        return null;
    }

    private static boolean isCommutative(String opcode) {
        return opcode.equals("add") || opcode.equals("mul") || opcode.equals("mulhu")
                || opcode.equals("and") || opcode.equals("xor");
    }
}
