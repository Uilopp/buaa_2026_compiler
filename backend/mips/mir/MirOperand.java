package backend.mips.mir;

public sealed interface MirOperand permits RegisterRef, MirMemRef, MirImmediate, MirLabel {
}
