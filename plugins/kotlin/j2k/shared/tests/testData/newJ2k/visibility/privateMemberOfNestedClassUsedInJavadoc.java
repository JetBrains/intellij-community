class Outer {
    /** Reads {@link A#secret}. */
    void f() {
    }

    static class A {
        private int secret;

        void g() {
            secret++;
        }
    }
}
