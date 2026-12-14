public class Outer {
    private final Bar bar = new Bar(1);

    void register(Runnable callback) {
        bar.registerCallback(callback);
    }

    private static void update(Object o) {
        if (o instanceof Opaque) {
            Opaque op = (Opaque) o;
            System.out.println(op.opaque);
        }
    }

    static class Opaque {
        private boolean opaque;
        private int onlyInside;

        void set(boolean v) {
            opaque = v;
            onlyInside++;
        }
    }

    class Bar {
        private Bar(int x) {}

        private void registerCallback(Runnable callback) {
            callback.run();
            helper();
        }

        private void helper() {}
    }
}
