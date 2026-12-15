class A {
    void foo(int a) {
        class Local {
            void baz() {
                System.out.println(<selection>a + 1</selection>);
            }
        }
        new Local().baz();
    }
}
