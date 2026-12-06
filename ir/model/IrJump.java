package ir.model;

public record IrJump(String targetLabel) implements IrInstruction {
    @Override
    public boolean isTerminator() {
        return true;
    }

    @Override
    public MemoryEffect memoryEffect() {
        return MemoryEffect.CONTROL;
    }
}
