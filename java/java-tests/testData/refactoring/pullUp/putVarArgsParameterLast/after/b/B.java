package b;

public class B {
    final String f;
    final String g;

    public B(String a, String... rest) {
        g = a;
        f = rest[0];
    }
}
