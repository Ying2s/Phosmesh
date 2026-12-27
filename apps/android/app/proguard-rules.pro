# The generated C bridge resolves these upcalls by exact JVM name/signature.
# Keep only the native ABI; ordinary app/model and generated helpers remain optimized.
-keep,allowoptimization class com.dian.generated.PlatformStorageCallbacks {
    public static void free(long);
    public static long clone(long);
    public static byte[] perform(long, long, byte[]);
}

-keep,allowoptimization class com.dian.generated.BoltFfiErrorBufferException {
    public <init>(byte[]);
}
