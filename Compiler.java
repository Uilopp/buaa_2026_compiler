import backend.mips.MipsGenerator;
import frontend.error.CompileError;
import frontend.lexer.Lexer;
import frontend.parser.Node;
import frontend.parser.Parser;
import frontend.semantic.SemanticAnalyzer;
import frontend.semantic.SemanticResult;
import ir.model.IrModule;
import ir.LlvmIrGenerator;
import ir.LlvmPrinter;
import opt.OptConfig;
import opt.OptPipeline;
import backend.mips.model.MipsModule;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class Compiler {
    // 编译行为在此集中配置，不依赖命令行参数
    private static final boolean PRINT_BEFORE_AND_AFTER = false;
    // IR 与 MIPS 结构校验总开关；正式编译保持 false，避免校验开销。
    private static final boolean VERIFY = false;

    public static void main(String[] args) throws IOException {
        String source = Files.readString(Paths.get("testfile.txt"));
        Lexer lexer = new Lexer(source);
        Parser parser = new Parser(lexer);
        Node cst = parser.parse();

        List<CompileError> errors = new ArrayList<>(parser.getErrors());
        errors.addAll(lexer.getErrors());
        SemanticResult semanticResult = null;
        if (errors.isEmpty()) {
            semanticResult = new SemanticAnalyzer().analyze(cst);
            errors.addAll(semanticResult.errors());
        }
        errors.sort(Comparator.comparingInt(CompileError::line));

        if (!errors.isEmpty()) {
            writeErrors(errors);
            return;
        }

        OptConfig optimization = new OptConfig(VERIFY);
        IrModule beforeModule = new LlvmIrGenerator().generate(cst, semanticResult);
        LlvmPrinter printer = new LlvmPrinter();
        MipsGenerator mipsGenerator = new MipsGenerator();
        boolean dump = PRINT_BEFORE_AND_AFTER;
        boolean needBefore = dump || !OptConfig.ENABLE_OPTIMIZATION;
        String llvmBefore = needBefore ? printer.print(beforeModule) : null;
        MipsModule beforeMips = needBefore ? mipsGenerator.generate(beforeModule) : null;
        String mipsBefore = needBefore ? beforeMips.render() : null;

        IrModule afterModule = OptPipeline.optimizeIr(beforeModule, optimization);
        String llvmAfter = printer.print(afterModule);
        MipsModule afterMips = OptPipeline.optimizeMips(
                mipsGenerator.generate(afterModule), optimization);
        String mipsAfter = afterMips.render();
        write("llvm_ir.txt", OptConfig.ENABLE_OPTIMIZATION ? llvmAfter : llvmBefore);
        write("mips.txt", OptConfig.ENABLE_OPTIMIZATION ? mipsAfter : mipsBefore);
        if (dump) {
            write("llvm_ir_before.txt", llvmBefore);
            write("llvm_ir_after.txt", llvmAfter);
            write("mips_before.txt", mipsBefore);
            write("mips_after.txt", mipsAfter);
        }
    }

    private static void writeErrors(List<CompileError> errors) throws IOException {
        StringBuilder output = new StringBuilder();
        for (CompileError error : errors) {
            output.append(error.format()).append(System.lineSeparator());
        }
        write("error.txt", output.toString());
    }

    private static void write(String path, String content) throws IOException {
        Files.writeString(Paths.get(path), content, StandardCharsets.UTF_8);
    }
}
