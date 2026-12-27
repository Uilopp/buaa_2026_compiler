package frontend.lexer;

import java.util.ArrayList;
import java.util.List;

// 字符/字符串字面量转义集中于此，避免前端与 IR 生成重复解读。
// 文法子节 3.(4)：CharConst 支持 \n \t \r \0 \\ \' 六种转义；
// 文法子节 3.(5)：StringConst 仅支持 \n，其余转义无需考虑。
public final class Literals {
    private Literals() {
    }

    // CharConst 形如 'x' 或 '\n'，返回对应 ASCII 码。
    public static char decodeChar(String lexeme) {
        String inner = lexeme.substring(1, lexeme.length() - 1);
        if (inner.isEmpty()) {
            return '\0';
        }
        if (inner.length() == 1) {
            return inner.charAt(0);
        }
        return switch (inner.charAt(1)) {
            case 'n' -> '\n';
            case 't' -> '\t';
            case 'r' -> '\r';
            case '0' -> '\0';
            case '\\' -> '\\';
            case '\'' -> '\'';
            default -> inner.charAt(1);
        };
    }

    // StringConst 形如 "..."，仅 \n 转义；返回按转义处理后的字节序列。
    public static List<Integer> decodeString(String lexeme) {
        String value = lexeme.substring(1, lexeme.length() - 1);
        List<Integer> bytes = new ArrayList<>();
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == '\\' && i + 1 < value.length() && value.charAt(i + 1) == 'n') {
                bytes.add((int) '\n');
                i++;
            } else {
                bytes.add((int) value.charAt(i));
            }
        }
        return bytes;
    }
}
