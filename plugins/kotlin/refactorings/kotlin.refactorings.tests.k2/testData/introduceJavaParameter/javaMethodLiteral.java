class J {
    int foo(int a) {
        return a + <selection>42</selection>;
    }
}

class Test {
    void test() {
        new J().foo(1);
    }
}