package opt;

import ir.IrVerifier;
import ir.model.IrModule;
import opt.ir.ConstantFoldingPass;
import opt.ir.CopyPropagationPass;
import opt.ir.DeadCodeEliminationPass;
import opt.ir.FunctionInliningPass;
import opt.ir.FunctionSpecializationPass;
import opt.ir.GlobalCodeMotionPass;
import opt.ir.GlobalMemoryOptimizationPass;
import opt.ir.GlobalValueNumberingPass;
import opt.ir.InstCombinePass;
import opt.ir.support.IrTransforms;
import opt.ir.LocalCsePass;
import opt.ir.LocalMemoryOptPass;
import opt.ir.LoopInvariantCodeMotionPass;
import opt.ir.Mem2RegPass;
import opt.ir.SimplifyCfgPass;
import opt.ir.StrengthReductionPass;
import opt.ir.TailCallOptPass;
import opt.ir.UnreachableBlockEliminationPass;
import opt.ir.UnusedFunctionEliminationPass;
import opt.mips.MipsDeadStoreEliminationPass;
import opt.mips.MipsGlobalRegisterPass;
import opt.mips.MipsGraphColoringPass;
import opt.mips.MipsLocalRegisterCachePass;
import opt.mips.MipsLoopRotationPass;
import opt.mips.MipsLoopUnrollPass;
import opt.mips.MipsMovePropagationPass;
import opt.mips.MipsPeepholePass;
import backend.mips.MipsVerifier;
import backend.mips.model.MipsModule;

// 集中注册 Pass；内存 IR 变换先于 Mem2Reg，SSA 优化统一位于其后
public final class OptPipeline {
    private OptPipeline() {
    }

    public static IrModule optimizeIr(IrModule input, OptConfig config) {
        if (config.verify()) {
            IrVerifier.verify(input);
        }

        PassManager<IrModule> preSsa = new PassManager<>();
        if (config.enabled(OptFlag.IR_FUNCTION_SPECIALIZATION)) {
            preSsa.add(new FunctionSpecializationPass());
        }
        if (config.enabled(OptFlag.IR_FUNCTION_INLINING)) {
            preSsa.add(new FunctionInliningPass());
        }
        if (config.enabled(OptFlag.IR_TAIL_CALL)) {
            preSsa.add(new TailCallOptPass());
        }
        if (config.enabled(OptFlag.IR_UNUSED_FUNCTION_ELIMINATION)) {
            preSsa.add(new UnusedFunctionEliminationPass());
        }
        if (config.enabled(OptFlag.IR_LOCAL_MEMORY_OPTIMIZATION)) {
            preSsa.add(new LocalMemoryOptPass());
        }
        IrModule result = runIrGroup(input, config, preSsa, false);

        PassManager<IrModule> ssa = new PassManager<>();
        if (config.enabled(OptFlag.IR_MEM2REG)) {
            ssa.add(new Mem2RegPass());
        }
        result = runIrGroup(result, config, ssa, false);
        result = cleanup(result, config);

        PassManager<IrModule> arithmetic = new PassManager<>();
        if (config.enabled(OptFlag.IR_STRENGTH_REDUCTION)) {
            arithmetic.add(new StrengthReductionPass());
        }
        if (config.enabled(OptFlag.IR_LOCAL_CSE)) {
            arithmetic.add(new LocalCsePass());
        }
        result = runIrGroup(result, config, arithmetic, true);

        PassManager<IrModule> memory = new PassManager<>();
        if (config.enabled(OptFlag.IR_GLOBAL_MEMORY_OPTIMIZATION)) {
            memory.add(new GlobalMemoryOptimizationPass());
        }
        result = runIrGroup(result, config, memory, true);

        PassManager<IrModule> lateSpecialization = new PassManager<>();
        if (config.enabled(OptFlag.IR_FUNCTION_SPECIALIZATION)) {
            lateSpecialization.add(new FunctionSpecializationPass());
        }
        result = runIrGroup(result, config, lateSpecialization, true);

        PassManager<IrModule> loop = new PassManager<>();
        if (config.enabled(OptFlag.IR_LICM)) {
            loop.add(new LoopInvariantCodeMotionPass());
        }
        if (config.enabled(OptFlag.IR_SIMPLIFY_CFG)) {
            loop.add(new SimplifyCfgPass());
        }
        result = runIrGroup(result, config, loop, true);

        PassManager<IrModule> motion = new PassManager<>();
        if (config.enabled(OptFlag.IR_GCM)) {
            motion.add(new GlobalCodeMotionPass());
        }
        result = runIrGroup(result, config, motion, false);
        return cleanup(result, config);
    }

    private static IrModule runIrGroup(IrModule input, OptConfig config,
                                       PassManager<IrModule> group, boolean withValueNumbering) {
        if (group.isEmpty()) {
            return input;
        }
        IrModule result = propagate(group.run(input, config), config);
        return withValueNumbering ? valueNumbering(result, config) : result;
    }

    private static IrModule valueNumbering(IrModule input, OptConfig config) {
        if (!config.enabled(OptFlag.IR_GVN)) {
            return input;
        }
        IrModule result = input;
        for (int round = 0; round < OptConfig.IR_GVN_MAX_ROUNDS; round++) {
            PassManager<IrModule> manager = new PassManager<>();
            manager.add(new GlobalValueNumberingPass());
            IrModule next = propagate(manager.run(result, config), config);
            if (IrTransforms.sameShape(result, next)) {
                return next;
            }
            result = next;
        }
        return result;
    }

    private static IrModule cleanup(IrModule input, OptConfig config) {
        PassManager<IrModule> cleanup = new PassManager<>();
        if (config.enabled(OptFlag.IR_UNREACHABLE_BLOCK_ELIMINATION)) {
            cleanup.add(new UnreachableBlockEliminationPass());
        }
        if (config.enabled(OptFlag.IR_DEAD_CODE_ELIMINATION)) {
            cleanup.add(new DeadCodeEliminationPass());
        }
        return cleanup.run(input, config);
    }

    private static IrModule propagate(IrModule input, OptConfig config) {
        PassManager<IrModule> manager = new PassManager<>();
        if (config.enabled(OptFlag.IR_CONSTANT_FOLDING)) {
            manager.add(new ConstantFoldingPass());
        }
        if (config.enabled(OptFlag.IR_INST_COMBINE)) {
            manager.add(new InstCombinePass());
        }
        if (config.enabled(OptFlag.IR_COPY_PROPAGATION)) {
            manager.add(new CopyPropagationPass());
        }
        if (manager.isEmpty()) {
            return input;
        }
        IrModule result = input;
        for (int round = 0; round < OptConfig.IR_PROPAGATE_MAX_ROUNDS; round++) {
            IrModule next = manager.run(result, config);
            if (IrTransforms.sameShape(result, next)) {
                return next;
            }
            result = next;
        }
        return result;
    }

    public static MipsModule optimizeMips(MipsModule input, OptConfig config) {
        if (config.verify()) {
            MipsVerifier.verify(input);
        }
        PassManager<MipsModule> manager = new PassManager<>();
        if (config.enabled(OptFlag.MIPS_LOOP_ROTATION)) {
            manager.add(new MipsLoopRotationPass());
        }
        if (config.enabled(OptFlag.MIPS_LOOP_UNROLL)) {
            manager.add(new MipsLoopUnrollPass());
        }
        if (config.enabled(OptFlag.MIPS_PEEPHOLE)) {
            manager.add(new MipsPeepholePass());
        }
        if (config.enabled(OptFlag.MIPS_REGISTER_CACHE)) {
            manager.add(new MipsLocalRegisterCachePass());
        }
        if (config.enabled(OptFlag.MIPS_MOVE_PROPAGATION)) {
            manager.add(new MipsMovePropagationPass());
        }
        if (config.enabled(OptFlag.MIPS_PEEPHOLE)) {
            manager.add(new MipsPeepholePass());
        }
        if (config.enabled(OptFlag.MIPS_DEAD_STORE_ELIMINATION)) {
            manager.add(new MipsDeadStoreEliminationPass());
        }
        if (config.enabled(OptFlag.MIPS_GRAPH_COLORING)) {
            manager.add(new MipsGraphColoringPass());
        } else if (config.enabled(OptFlag.MIPS_GLOBAL_REGISTER_ALLOCATION)) {
            manager.add(new MipsGlobalRegisterPass());
        }
        if (config.enabled(OptFlag.MIPS_MOVE_PROPAGATION)) {
            manager.add(new MipsMovePropagationPass());
        }
        if (config.enabled(OptFlag.MIPS_PEEPHOLE)) {
            manager.add(new MipsPeepholePass());
        }
        return manager.run(input, config);
    }
}
