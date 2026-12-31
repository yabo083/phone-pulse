# Phone Pulse R8 rules — aggressive size reduction while preserving Android components

-keep class miyakko.phonepulse.PulseService { *; }
-keep class miyakko.phonepulse.PulseAlarmReceiver { *; }
-keep class miyakko.phonepulse.BootReceiver { *; }
-keep class miyakko.phonepulse.SyncWorker { *; }

# Keep WorkManager reflection constructor
-keepclassmembers class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Strip verbose debug logs in release
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
