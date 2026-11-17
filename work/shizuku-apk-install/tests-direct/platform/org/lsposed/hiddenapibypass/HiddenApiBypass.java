package org.lsposed.hiddenapibypass;
public final class HiddenApiBypass {
    public static boolean enabled,allowed=true;public static int calls;public static String[] prefixes;
    public static boolean addHiddenApiExemptions(String... values){calls++;prefixes=values;enabled=allowed;return allowed;}
}
