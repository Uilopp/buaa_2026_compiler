package opt.mips.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

// 汇编文本与共享指令模型之间的转换
public final class MipsAssembly {
    private MipsAssembly() {
    }

    public static List<String> lines(String input) {
        return new ArrayList<>(Arrays.asList(input.split("\\R")));
    }

    public static String text(List<String> lines) {
        return String.join("\n", lines) + "\n";
    }

    public static boolean isLabel(String raw) {
        return raw.trim().endsWith(":");
    }

    public static boolean isDirective(String raw) {
        return raw.trim().startsWith(".");
    }

    public static String labelName(String raw) {
        String line = raw.trim();
        return isLabel(line) ? line.substring(0, line.length() - 1) : "";
    }
}
