public class TestAnonymousClassWithLegacySignature {
    interface Predicate<T> {
        boolean apply(T value);
    }

    static class Target<T> {
        Predicate<T> create() {
            return new Predicate<T>() {
                public boolean apply(T value) {
                    return value != null;
                }
            };
        }
    }

    public static void main(String[] args) {

    }
}