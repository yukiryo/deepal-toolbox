package rikka.shizuku;
public final class Shizuku {
    public static boolean running=true,granted=true;public static int uid=2000,version=13,permissionCode;
    public static boolean pingBinder(){return running;}public static int checkSelfPermission(){return granted?0:-1;}
    public static int getUid(){return uid;}public static int getVersion(){return version;}
    public static void requestPermission(int code){permissionCode=code;}
}
