package ir;

import ir.model.*;
import java.util.List;

// 输出使用有类型指针的 LLVM 12 文本 IR
public final class LlvmPrinter {
    public String print(IrModule module) {
        StringBuilder output = new StringBuilder();
        for (String name : module.runtimeFunctions()) {
            RuntimeLibrary.Signature signature = RuntimeLibrary.signature(name);
            output.append("declare ").append(signature.returnType().llvmName())
                    .append(" @").append(name).append('(');
            appendTypes(output, signature.parameterTypes());
            output.append(")\n");
        }
        for (IrGlobalVariable global : module.globals()) {
            printGlobal(output, global);
        }
        for (IrFunction function : module.functions()) {
            if (!output.isEmpty() && output.charAt(output.length() - 1) == '\n') {
                output.append('\n');
            }
            printFunction(output, function);
        }
        return output.toString();
    }

    private void printGlobal(StringBuilder output, IrGlobalVariable global) {
        output.append(global.reference()).append(" = ");
        if (global.privateConstant()) {
            output.append("private unnamed_addr constant ");
        } else {
            output.append("global ");
        }
        output.append(global.valueType().llvmName()).append(' ');
        if (global.valueType().isArray() && global.isZeroInitialized()) {
            output.append("zeroinitializer");
        } else if (global.valueType().isArray()) {
            output.append('[');
            List<IrConstant> values = global.initializer();
            for (int i = 0; i < values.size(); i++) {
                if (i > 0) {
                    output.append(", ");
                }
                appendTypedValue(output, values.get(i));
            }
            output.append(']');
        } else {
            output.append(global.initializer().get(0).value());
        }
        output.append('\n');
    }

    private void printFunction(StringBuilder output, IrFunction function) {
        output.append("define ").append(function.returnType().llvmName())
                .append(" @").append(function.name()).append('(');
        List<IrRegister> parameters = function.parameters();
        for (int i = 0; i < parameters.size(); i++) {
            if (i > 0) {
                output.append(", ");
            }
            IrRegister parameter = parameters.get(i);
            output.append(parameter.type().llvmName()).append(' ')
                    .append(parameter.reference());
        }
        output.append(") {\n");
        for (IrBasicBlock block : function.basicBlocks()) {
            output.append(block.label()).append(":\n");
            for (IrInstruction instruction : block.instructions()) {
                output.append("  ");
                printInstruction(output, instruction);
                output.append('\n');
            }
        }
        output.append("}\n");
    }

    private void printInstruction(StringBuilder output, IrInstruction instruction) {
        if (instruction instanceof IrAlloca alloca) {
            output.append(alloca.result().reference()).append(" = alloca ")
                    .append(alloca.allocatedType().llvmName());
        } else if (instruction instanceof IrLoad load) {
            output.append(load.result().reference()).append(" = load ")
                    .append(load.result().type().llvmName()).append(", ")
                    .append(load.pointer().type().llvmName()).append(' ')
                    .append(load.pointer().reference());
        } else if (instruction instanceof IrStore store) {
            output.append("store ");
            appendTypedValue(output, store.value());
            output.append(", ").append(store.pointer().type().llvmName())
                    .append(' ').append(store.pointer().reference());
        } else if (instruction instanceof IrBinary binary) {
            output.append(binary.result().reference()).append(" = ")
                    .append(binary.opcode().text()).append(' ')
                    .append(binary.left().type().llvmName()).append(' ')
                    .append(binary.left().reference()).append(", ")
                    .append(binary.right().reference());
        } else if (instruction instanceof IrCompare compare) {
            output.append(compare.result().reference()).append(" = icmp ")
                    .append(compare.predicate().text()).append(' ')
                    .append(compare.left().type().llvmName()).append(' ')
                    .append(compare.left().reference()).append(", ")
                    .append(compare.right().reference());
        } else if (instruction instanceof IrCast cast) {
            output.append(cast.result().reference()).append(" = ")
                    .append(cast.opcode().text()).append(' ')
                    .append(cast.value().type().llvmName()).append(' ')
                    .append(cast.value().reference()).append(" to ")
                    .append(cast.targetType().llvmName());
        } else if (instruction instanceof IrGep gep) {
            output.append(gep.result().reference()).append(" = getelementptr ")
                    .append(gep.sourceType().llvmName()).append(", ")
                    .append(gep.pointer().type().llvmName()).append(' ')
                    .append(gep.pointer().reference());
            for (IrValue index : gep.indices()) {
                output.append(", ").append(index.type().llvmName()).append(' ')
                        .append(index.reference());
            }
        } else if (instruction instanceof IrCall call) {
            if (call.result() != null) {
                output.append(call.result().reference()).append(" = ");
            }
            output.append("call ").append(call.returnType().llvmName())
                    .append(" @").append(call.functionName()).append('(');
            for (int i = 0; i < call.arguments().size(); i++) {
                if (i > 0) {
                    output.append(", ");
                }
                appendTypedValue(output, call.arguments().get(i));
            }
            output.append(')');
        } else if (instruction instanceof IrPhi phi) {
            output.append(phi.result().reference()).append(" = phi ")
                    .append(phi.result().type().llvmName()).append(' ');
            for (int i = 0; i < phi.operands().size(); i++) {
                if (i > 0) {
                    output.append(", ");
                }
                IrPhiOperand operand = phi.operands().get(i);
                output.append('[').append(operand.value().reference())
                        .append(", %").append(operand.label()).append(']');
            }
        } else if (instruction instanceof IrBranch branch) {
            output.append("br i1 ").append(branch.condition().reference())
                    .append(", label %").append(branch.trueLabel())
                    .append(", label %").append(branch.falseLabel());
        } else if (instruction instanceof IrJump jump) {
            output.append("br label %").append(jump.targetLabel());
        } else if (instruction instanceof IrMove move) {
            output.append(move.result().reference()).append(" = ");
            if (move.result().type().isPointer()) {
                output.append("bitcast ").append(move.value().type().llvmName()).append(' ')
                        .append(move.value().reference()).append(" to ")
                        .append(move.result().type().llvmName());
            } else {
                output.append("add ").append(move.result().type().llvmName())
                        .append(" 0, ").append(move.value().reference());
            }
        } else if (instruction instanceof IrReturn ret) {
            output.append("ret ");
            if (ret.value() == null) {
                output.append("void");
            } else {
                appendTypedValue(output, ret.value());
            }
        } else {
            throw new UnsupportedOperationException(
                    "未知 LLVM IR 指令 " + instruction.getClass().getSimpleName());
        }
    }

    private void appendTypes(StringBuilder output, List<IrType> types) {
        for (int i = 0; i < types.size(); i++) {
            if (i > 0) {
                output.append(", ");
            }
            output.append(types.get(i).llvmName());
        }
    }

    private void appendTypedValue(StringBuilder output, IrValue value) {
        output.append(value.type().llvmName()).append(' ').append(value.reference());
    }
}
