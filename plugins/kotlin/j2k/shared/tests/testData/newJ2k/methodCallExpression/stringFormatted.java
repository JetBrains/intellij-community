public class Test {
    String describe(String name, int count, Object[] rest) {
        String first = "%s: %d".formatted(name, count);
        String second = "%s %s".formatted(rest);
        return first + second;
    }
}
