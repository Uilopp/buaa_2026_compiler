package ir.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class IrFunction {
    private final String name;
    private final IrType returnType;
    private final List<IrRegister> parameters;
    private final List<IrBasicBlock> basicBlocks = new ArrayList<>();

    public IrFunction(String name, IrType returnType, List<IrRegister> parameters) {
        this.name = name;
        this.returnType = returnType;
        this.parameters = List.copyOf(parameters);
    }

    public String name() {
        return name;
    }

    public IrType returnType() {
        return returnType;
    }

    public List<IrRegister> parameters() {
        return parameters;
    }

    public List<IrBasicBlock> basicBlocks() {
        return Collections.unmodifiableList(basicBlocks);
    }

    public void addBasicBlock(IrBasicBlock block) {
        basicBlocks.add(block);
    }
}
