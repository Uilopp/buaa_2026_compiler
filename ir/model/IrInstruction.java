package ir.model;

import java.util.List;
import java.util.Optional;

public interface IrInstruction {
    enum MemoryEffect {
        NONE(false), READ(false), WRITE(true), READ_WRITE(true), CONTROL(true);

        private final boolean sideEffecting;

        MemoryEffect(boolean sideEffecting) {
            this.sideEffecting = sideEffecting;
        }

        public boolean sideEffecting() {
            return sideEffecting;
        }
    }

    default Optional<IrRegister> definition() {
        return Optional.empty();
    }

    default List<IrValue> inputs() {
        return List.of();
    }

    default IrInstruction withInputs(List<IrValue> inputs) {
        if (!inputs.isEmpty()) {
            throw new IllegalArgumentException("该指令不接受输入操作数");
        }
        return this;
    }

    default boolean isTerminator() {
        return false;
    }

    default MemoryEffect memoryEffect() {
        return MemoryEffect.NONE;
    }

    default boolean hasSideEffects() {
        return memoryEffect().sideEffecting();
    }
}
