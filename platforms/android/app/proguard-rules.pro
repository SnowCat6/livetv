# R8: консервативные правила для LiveTV.
# Автор: SnowCat.

# Экран спайка запускается по имени через Class.forName в debug/universal.
-keep class ru.vpro.android.livetv.spike.SpikeActivity { *; }

# Имена констант enum читаются через valueOf(name) (звуки игры, тона).
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Модели и Activity манифеста R8 видит напрямую; reflection к framework-классам
# (TvInputInfo.loadLabel, TvTrackInfo.getEncoding, SystemProperties) не требует
# keep-правил: эти имена принадлежат системе и не обфусцируются.
