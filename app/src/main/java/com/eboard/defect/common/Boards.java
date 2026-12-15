package com.eboard.defect.common;

/** The board types the app knows. Each board has its own model on the display and the RealWear. */
public final class Boards {
    /** Keys used in storage and messages. Add "C" here (and a label) to support a third board. */
    public static final String[] KEYS = {"A", "B"};

    private Boards() {}

    public static String label(String key) {
        return "Board " + key;
    }

    public static boolean isValid(String key) {
        for (String k : KEYS) if (k.equals(key)) return true;
        return false;
    }

    public static int indexOf(String key) {
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i].equals(key)) return i;
        return 0;
    }
}
