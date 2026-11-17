package android.content;
public final class ComponentName {
    final String packageName;
    public ComponentName(Context context,Class<?> type){packageName=context.getPackageName();}
    public ComponentName(Context context,String packageName){this.packageName=packageName;}
    public String getPackageName(){return packageName;}
}
