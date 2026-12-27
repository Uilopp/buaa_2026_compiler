package opt.ir.support;

import ir.model.*;

import java.util.HashSet;
import java.util.Set;

// 面向 SysY IR 的轻量别名判断：独立全局/栈对象不别名，恒定不重叠偏移不别名
public final class AliasAnalysis {
    private record PointerBase(IrValue base, int offset, boolean constantOffset) {
    }

    private final DefUseAnalysis defUse;

    public AliasAnalysis(IrFunction function) {
        this.defUse = new DefUseAnalysis(function);
    }

    public boolean mayAlias(IrValue left, IrValue right) {
        if (left.equals(right)) {
            return true;
        }
        PointerBase a = baseOf(left, new HashSet<>());
        PointerBase b = baseOf(right, new HashSet<>());
        if (!a.base().equals(b.base())) {
            return !(independent(a.base()) && independent(b.base()));
        }
        if (a.constantOffset() && b.constantOffset()) {
            if (a.offset() == b.offset()) {
                return true;
            }
            long aStart = a.offset();
            long bStart = b.offset();
            long aEnd = aStart + sizeOf(left.type().elementType());
            long bEnd = bStart + sizeOf(right.type().elementType());
            return aStart < bEnd && bStart < aEnd;
        }
        return true;
    }

    private boolean independent(IrValue base) {
        if (base instanceof IrGlobalVariable) {
            return true;
        }
        return base instanceof IrRegister register && defUse.definitionOf(register) instanceof IrAlloca;
    }

    private PointerBase baseOf(IrValue pointer, Set<IrRegister> visited) {
        if (pointer instanceof IrGlobalVariable) {
            return new PointerBase(pointer, 0, true);
        }
        if (!(pointer instanceof IrRegister register) || !visited.add(register)) {
            return new PointerBase(pointer, 0, false);
        }
        IrInstruction definition = defUse.definitionOf(register);
        if (definition instanceof IrAlloca) {
            return new PointerBase(pointer, 0, true);
        }
        if (definition instanceof IrCast cast && cast.opcode() == CastOpcode.BITCAST) {
            return baseOf(cast.value(), visited);
        }
        if (definition instanceof IrGep gep) {
            PointerBase base = baseOf(gep.pointer(), visited);
            IrType sourceType = gep.sourceType();
            IrType elementType = sourceType.isArray() ? sourceType.elementType() : sourceType;
            int position = sourceType.isArray() ? 1 : 0;
            if (gep.indices().size() <= position
                    || !(gep.indices().get(position) instanceof IrConstant index)) {
                return new PointerBase(base.base(), base.offset(), false);
            }
            return new PointerBase(base.base(),
                    base.offset() + index.value() * sizeOf(elementType), base.constantOffset());
        }
        return new PointerBase(pointer, 0, false);
    }

    private int sizeOf(IrType type) {
        if (type.isArray()) {
            return type.arrayLength() * sizeOf(type.elementType());
        }
        if (type.isPointer() || type == IrType.I32) {
            return 4;
        }
        return Math.max(1, type.bits() / 8);
    }
}
