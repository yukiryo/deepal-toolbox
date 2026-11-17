package dev.deepal.toolbox.autoscale;

/** One revision must identify one complete settings snapshot. */
final class SettingsSnapshot {
    interface Source {
        String string(String key,String fallback);
        int integer(String key,int fallback);
        boolean bool(String key,boolean fallback);
    }
    final String packageName,appLabel,revision,rulesJson;
    final int scalePercent;
    final boolean enabled;
    private SettingsSnapshot(Source source) {
        packageName=source.string("packageName","");appLabel=source.string("appLabel","");
        scalePercent=source.integer("scalePercent",100);enabled=source.bool("enabled",false);
        revision=source.string("revision","initial");
        rulesJson=source.string("rulesJson",null);
    }
    static SettingsSnapshot read(Object lock,Source source) {
        synchronized(lock){return new SettingsSnapshot(source);}
    }
}
