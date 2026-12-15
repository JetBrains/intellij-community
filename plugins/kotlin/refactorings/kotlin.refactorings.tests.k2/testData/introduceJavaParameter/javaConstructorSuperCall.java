class J {
    int x;

    J(int a) {
        x = a + <selection>42</selection>;
    }
}

class Test {
    void test() {
        new J(1);
    }
}