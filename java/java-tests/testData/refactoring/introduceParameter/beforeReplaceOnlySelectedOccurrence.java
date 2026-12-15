class Test {
    int foo(int a) {
        int x = <selection>Math.abs(-1)</selection>;
        int y = Math.abs(-1);
        return a + x + y;
    }

    void bar() {
        foo(1);
    }
}
