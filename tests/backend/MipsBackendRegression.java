import backend.mips.MipsGenerator;
import backend.mips.MipsVerifier;
import backend.mips.model.*;
import opt.mips.support.MipsCfg;
import frontend.error.CompileError;
import frontend.lexer.Lexer;
import frontend.parser.Node;
import frontend.parser.Parser;
import frontend.semantic.SemanticAnalyzer;
import frontend.semantic.SemanticResult;
import ir.LlvmIrGenerator;
import ir.model.IrModule;
import opt.OptConfig;
import opt.OptPipeline;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 无第三方依赖的后端回归入口：编译、结构校验、优化和汇编解析往返。
public final class MipsBackendRegression {
    private static final Map<String, String> CASES = new LinkedHashMap<>();

    static {
        CASES.put("calls-globals-loop", """
                int values[4] = {1, 2, 0, 4};
                int zeros[3];
                int sum6(int a, int b, int c, int d, int e, int f) {
                    return a + b + c + d + e + f;
                }
                int sum(int n) {
                    int total = 0;
                    int i = 0;
                    while (i < n) {
                        if (i % 2 == 0) { total = total + i; }
                        else { total = total - 1; }
                        i = i + 1;
                    }
                    return total;
                }
                int main() {
                    int x = sum(values[1]);
                    int y = sum6(x, 1, 2, 3, 4, 5);
                    zeros[0] = y;
                    return zeros[0];
                }
                """);
        CASES.put("phi-parallel-copy", """
                int main() {
                    int a = 1;
                    int b = 2;
                    int i = 0;
                    while (i < 5) {
                        int old = a;
                        a = b;
                        b = old;
                        i = i + 1;
                    }
                    if (a == 2) { return b; }
                    return a;
                }
                """);
        CASES.put("large-frame", """
                int main() {
                    int values[9000];
                    values[0] = 3;
                    values[8999] = values[0] + 2;
                    return values[8999];
                }
                """);
        CASES.put("recursion-runtime", """
                int fib(int n) {
                    if (n < 2) { return n; }
                    return fib(n - 1) + fib(n - 2);
                }
                int main() {
                    int value = get_int();
                    put_int(fib(value));
                    return 0;
                }
                """);
        CASES.put("syscall-live-stack-slot", """
                int identity(int value) {
                    return value;
                }
                int main() {
                    int values[2] = {4, 5};
                    put_int(values[0]);
                    int temporary = identity(9);
                    put_int(temporary);
                    return values[1];
                }
                """);
    }

    public static void main(String[] args) {
        for (Map.Entry<String, String> test : CASES.entrySet()) {
            runCase(test.getKey(), test.getValue());
            System.out.println("PASS " + test.getKey());
        }
        System.out.println("MIPS backend regression: " + CASES.size() + " cases passed");
    }

    private static void runCase(String name, String source) {
        Lexer lexer = new Lexer(source);
        Parser parser = new Parser(lexer);
        Node cst = parser.parse();
        List<CompileError> errors = new ArrayList<>(parser.getErrors());
        errors.addAll(lexer.getErrors());
        SemanticResult semantic = new SemanticAnalyzer().analyze(cst);
        errors.addAll(semantic.errors());
        if (!errors.isEmpty()) {
            throw new AssertionError(name + " 前端错误: " + errors);
        }

        IrModule before = new LlvmIrGenerator().generate(cst, semantic);
        MipsModule unoptimized = new MipsGenerator().generate(before);
        MipsVerifier.verify(unoptimized);
        assertRoundTrip(name, unoptimized);

        OptConfig config = new OptConfig(true);
        IrModule after = OptPipeline.optimizeIr(before, config);
        MipsModule optimized = OptPipeline.optimizeMips(
                new MipsGenerator().generate(after), config);
        MipsVerifier.verify(optimized);
        assertRoundTrip(name, optimized);
        int syscallEdges = countSyscallFallThroughEdges(optimized);
        if (name.equals("syscall-live-stack-slot") && syscallEdges == 0) {
            throw new AssertionError(name + " 未覆盖 syscall 顺序后继");
        }
    }

    private static int countSyscallFallThroughEdges(MipsModule module) {
        int count = 0;
        for (MipsFunction function : module.functions()) {
            MipsCfg cfg = new MipsCfg(function);
            List<MipsBasicBlock> blocks = function.blocks();
            for (int i = 0; i + 1 < blocks.size(); i++) {
                List<MipsInstruction> instructions = blocks.get(i).instructions();
                if (instructions.isEmpty()) {
                    continue;
                }
                MipsInstruction last = instructions.get(instructions.size() - 1);
                if (last.opcode() == MipsOpcode.SYSCALL) {
                    if (!cfg.successors(i).contains(i + 1)) {
                        throw new AssertionError(function.name() + " 的 syscall 错误切断 CFG");
                    }
                    count++;
                }
            }
        }
        return count;
    }

    private static void assertRoundTrip(String name, MipsModule module) {
        String text = module.render();
        MipsModule parsed = MipsAssembly.parse(text);
        MipsVerifier.verify(parsed);
        String renderedAgain = parsed.render();
        if (!text.equals(renderedAgain)) {
            throw new AssertionError(name + " 汇编解析往返不一致");
        }
    }
}
