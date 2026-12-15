class Test {
    int foo(int a, int anObject) {
        int x = anObject;
        int y = Math.abs(-1);
        return a + x + y;
    }

    void bar() {
        foo(1, Math.abs(-1));
    }
}
