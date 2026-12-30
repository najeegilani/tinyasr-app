package io.github.najeegilani.voicetyping;

/** The JNI bridge in jni/voice_jni.c. All calls of one model come from the same thread. */
final class Native {
    static { System.loadLibrary("voice"); }

    private Native() {}

    static native void pin(long cpuMask);
    static native long load(String asrPath, String vadPath, int threads);
    static native void free(long model);
    static native long begin(long model, String lang, boolean lowCpu);
    /** Mono 16 kHz audio in [-1, 1]; returns a UTF-8 JSON array of events. */
    static native byte[] push(long session, float[] pcm, int n);
    static native byte[] finish(long session);
    static native void end(long session);
}
