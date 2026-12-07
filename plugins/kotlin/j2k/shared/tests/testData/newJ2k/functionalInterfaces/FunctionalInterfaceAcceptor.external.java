class Acceptor {
    private Face face;

    public Face getFace() {
        return face;
    }

    public void setFace(Face face) {
        this.face = face;
    }

    public void acceptFace(Face face) {
    }

    public void acceptFaces(Face first, Face second) {
    }

    public void acceptPrefixed(String prefix, Face face) {
    }

    public void acceptObject(Object callback) {
    }

    public void select(IntFace face) {
    }

    public void select(StringFace face) {
    }
}

interface Face {
    void subject(String p);
}

interface IntFace {
    int subject(String p);
}

interface StringFace {
    String subject(String p);
}
