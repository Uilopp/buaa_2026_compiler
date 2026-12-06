package backend.mips.model;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

public record MipsData(Kind kind, int argument, String label, List<Integer> values) {
    public enum Kind { ALIGN, LABEL, SPACE, WORD, BYTE }

    public MipsData {
        values = List.copyOf(values);
    }

    public static MipsData align(int exponent) {
        return new MipsData(Kind.ALIGN, exponent, null, List.of());
    }

    public static MipsData label(String name) {
        return new MipsData(Kind.LABEL, 0, Objects.requireNonNull(name), List.of());
    }

    public static MipsData space(int size) {
        return new MipsData(Kind.SPACE, size, null, List.of());
    }

    public static MipsData words(List<Integer> values) {
        return new MipsData(Kind.WORD, 0, null, values);
    }

    public static MipsData bytes(List<Integer> values) {
        return new MipsData(Kind.BYTE, 0, null, values);
    }

    public static MipsData parse(String raw) {
        String line = raw.trim();
        if (line.endsWith(":")) {
            return label(line.substring(0, line.length() - 1));
        }
        String[] parts = line.split("\\s+", 2);
        return switch (parts[0]) {
            case ".align" -> align(Integer.parseInt(parts[1]));
            case ".space" -> space(Integer.parseInt(parts[1]));
            case ".word" -> words(parseValues(parts[1]));
            case ".byte" -> bytes(parseValues(parts[1]));
            default -> throw new IllegalArgumentException("未知 MIPS 数据指令: " + raw);
        };
    }

    private static List<Integer> parseValues(String input) {
        return Arrays.stream(input.split(",")).map(String::trim).map(Integer::decode).toList();
    }

    public String format() {
        return switch (kind) {
            case ALIGN -> ".align " + argument;
            case LABEL -> label + ":";
            case SPACE -> "    .space " + argument;
            case WORD -> "    .word " + joinValues();
            case BYTE -> "    .byte " + joinValues();
        };
    }

    private String joinValues() {
        return values.stream().map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(", "));
    }
}
