class Outer {
    void f(I i) {
        i.m();
    }

    interface I {
        private void m() {
        }

        default void d() {
            m();
        }
    }
}
