package dev.urvpn.tunnel.core;

/** An ISO 3166-1 alpha-2 country code as a flag emoji ("" when the code is not usable). */
public final class Flags {
    private Flags() {}

    public static String emoji(String code) {
        if (code == null || code.length() != 2) return "";
        char a = Character.toUpperCase(code.charAt(0));
        char b = Character.toUpperCase(code.charAt(1));
        if (a < 'A' || a > 'Z' || b < 'A' || b > 'Z') return "";
        return new String(Character.toChars(0x1F1E6 + (a - 'A'))) + new String(Character.toChars(0x1F1E6 + (b - 'A')));
    }
}
