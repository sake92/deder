package lib;

import java.util.List;

public class Platform {
    public static String name() {
        // getFirst is new in Java 21
        return List.of("21").getFirst();
    }

    public static String describe() {
        return name() + "/" + Helper.only17();
    }
}
