# Phone Pulse R8 rules — aggressive size reduction while preserving Android components

-keep class miyakko.phonepulse.PulseService { *; }
-keep class miyakko.phonepulse.PulseAlarmReceiver { *; }
-keep class miyakko.phonepulse.BootReceiver { *; }
-keep class miyakko.phonepulse.SyncWorker { *; }

# Keep WorkManager reflection constructor
-keepclassmembers class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Health Connect 记录类按反射字段解析，必须整体保留（含泛型/嵌套类型名）
-keep class androidx.health.connect.client.records.** { *; }
-keepnames class androidx.health.connect.client.**

# Strip verbose debug logs in release
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
