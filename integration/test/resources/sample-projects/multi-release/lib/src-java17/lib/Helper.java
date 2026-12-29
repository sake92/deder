package lib;

class Helper {
    // a record needs --release 16 or newer
    record Name(String value) {}

    static String name() {
        return new Name("17 helper").value();
    }

    // not in the base class: the sources for Java 21 must see this one
    static String only17() {
        return name();
    }
}
