class Outer {
    A a = new A(1);

    static class A {
        private A(int x) {
            this();
        }

        private A() {
        }
    }

    static class B {
        private B() {
        }
    }

    static class C extends B {
    }
}
