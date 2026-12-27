package opt;

import backend.mips.MipsVerifier;
import backend.mips.mir.MirModule;
import backend.mips.model.MipsModule;
import ir.IrVerifier;
import ir.model.IrModule;
import opt.ir.ConstantFoldingPass;
import opt.ir.CopyPropagationPass;
import opt.ir.DeadCodeEliminationPass;
import opt.ir.FunctionInliningPass;
import opt.ir.GlobalValueNumberingPass;
import opt.ir.InstCombinePass;
import opt.ir.IrPassContext;
import opt.ir.IrPassObserver;
import opt.ir.LoopInvariantCodeMotionPass;
import opt.ir.Mem2RegPass;
import opt.ir.StrengthReductionPass;
import opt.ir.UnreachableBlockEliminationPass;
import opt.ir.UnusedFunctionEliminationPass;
import opt.mips.MipsDeadStoreEliminationPass;
import opt.mips.MipsCountedLoopBranchPass;
import opt.mips.MipsLoopConstantHoistingPass;
import opt.mips.MipsLoopUnrollingPass;
import opt.mips.MipsLoopRotationPass;
import opt.mips.MipsPassContext;
import opt.mips.MipsPeepholePass;
import opt.mips.MipsRegisterAllocator;

// 集中组装管线；通用执行器和具体模块的 verifier、上下文在此绑定。
public final class OptPipeline {
    private OptPipeline() {
    }

    public static IrModule optimizeIr(IrModule input, OptConfig config) {
        IrPassContext context = new IrPassContext(config);
        if (config.verify()) {
            IrVerifier.verify(input);
        }

        PassManager<IrModule, IrPassContext> preSsa = newIrManager();
        addIf(preSsa, config, OptFlag.IR_FUNCTION_INLINING, new FunctionInliningPass());
        // 删除无引用定义属于模块整理，不随优化开关关闭。
        preSsa.add(new UnusedFunctionEliminationPass());
        IrModule result = runIrGroup(input, context, preSsa, false);

        PassManager<IrModule, IrPassContext> ssa = newIrManager();
        addIf(ssa, config, OptFlag.IR_MEM2REG, new Mem2RegPass());
        result = runIrGroup(result, context, ssa, false);
        result = cleanup(result, context);

        PassManager<IrModule, IrPassContext> arithmetic = newIrManager();
        addIf(arithmetic, config, OptFlag.IR_STRENGTH_REDUCTION, new StrengthReductionPass());
        result = runIrGroup(result, context, arithmetic, true);

        PassManager<IrModule, IrPassContext> loop = newIrManager();
        addIf(loop, config, OptFlag.IR_LICM, new LoopInvariantCodeMotionPass());
        result = runIrGroup(result, context, loop, true);

        return cleanup(result, context);
    }

    private static PassManager<IrModule, IrPassContext> newIrManager() {
        return new PassManager<>(IrVerifier::verify, IrPassObserver.INSTANCE);
    }

    private static IrModule runIrGroup(IrModule input, IrPassContext context,
                                       PassManager<IrModule, IrPassContext> group,
                                       boolean withValueNumbering) {
        if (group.isEmpty()) {
            return input;
        }
        IrModule result = propagate(group.run(input, context), context);
        return withValueNumbering ? valueNumbering(result, context) : result;
    }

    private static IrModule valueNumbering(IrModule input, IrPassContext context) {
        if (!context.config().enabled(OptFlag.IR_GVN)) {
            return input;
        }
        IrModule result = input;
        for (int round = 0; round < OptConfig.IR_GVN_MAX_ROUNDS; round++) {
            PassManager<IrModule, IrPassContext> manager = newIrManager()
                    .add(new GlobalValueNumberingPass());
            IrModule next = propagate(manager.run(result, context), context);
            if (next == result) {
                return next;
            }
            result = next;
        }
        return result;
    }

    private static IrModule cleanup(IrModule input, IrPassContext context) {
        PassManager<IrModule, IrPassContext> cleanup = newIrManager()
                .add(new UnreachableBlockEliminationPass());
        if (context.config().enabled(OptFlag.IR_DEAD_CODE_ELIMINATION)) {
            cleanup.add(new DeadCodeEliminationPass());
        }
        return cleanup.run(input, context);
    }

    private static IrModule propagate(IrModule input, IrPassContext context) {
        PassManager<IrModule, IrPassContext> manager = newIrManager();
        if (context.config().enabled(OptFlag.IR_CONSTANT_FOLDING)) {
            manager.add(new ConstantFoldingPass());
        }
        if (context.config().enabled(OptFlag.IR_INST_COMBINE)) {
            manager.add(new InstCombinePass());
        }
        if (context.config().enabled(OptFlag.IR_COPY_PROPAGATION)) {
            manager.add(new CopyPropagationPass());
        }
        if (manager.isEmpty()) {
            return input;
        }
        IrModule result = input;
        for (int round = 0; round < OptConfig.IR_PROPAGATE_MAX_ROUNDS; round++) {
            IrModule next = manager.run(result, context);
            if (next == result) {
                return next;
            }
            result = next;
        }
        return result;
    }

    private static <M, C extends PassContext> void addIf(
            PassManager<M, C> manager, OptConfig config, OptFlag flag, OptPass<M, C> pass) {
        if (config.enabled(flag)) {
            manager.add(pass);
        }
    }

    public static MipsModule optimizeMips(MirModule input, OptConfig config) {
        // 分配是 MIR 到最终机器码的边界；后续 Pass 只接受全部为物理寄存器的 MipsModule。
        MipsModule allocated = new MipsRegisterAllocator().allocate(input, config);
        if (config.verify()) {
            MipsVerifier.verify(allocated);
        }
        MipsPassContext context = new MipsPassContext(config);
        PassManager<MipsModule, MipsPassContext> manager = new PassManager<>(MipsVerifier::verify);
        addIf(manager, config, OptFlag.MIPS_PEEPHOLE, new MipsPeepholePass());
        addIf(manager, config, OptFlag.MIPS_DEAD_STORE_ELIMINATION, new MipsDeadStoreEliminationPass());
        addIf(manager, config, OptFlag.MIPS_LOOP_ROTATION, new MipsLoopRotationPass());
        addIf(manager, config, OptFlag.MIPS_LOOP_CONSTANT_HOISTING,
                new MipsLoopConstantHoistingPass());
        addIf(manager, config, OptFlag.MIPS_COUNTED_LOOP_BRANCH,
                new MipsCountedLoopBranchPass());
        addIf(manager, config, OptFlag.MIPS_LOOP_UNROLLING, new MipsLoopUnrollingPass());
        addIf(manager, config, OptFlag.MIPS_PEEPHOLE, new MipsPeepholePass());
        return manager.run(allocated, context);
    }
}
