// JNI bridge between the app and tinyasr (include/tinyasr.h). Text crosses as UTF-8 byte arrays, because
// NewStringUTF expects "modified" UTF-8.
#include <jni.h>
#include "tinyasr.h"

// The few libc declarations needed (the build has no NDK headers).
extern int sched_setaffinity(int pid, size_t size, const void *mask);
struct ts { long sec, nsec; };
extern int clock_gettime(int clock, struct ts *t);
extern size_t strlen(const char *s);

#define F(ret, name) JNIEXPORT ret JNICALL Java_io_github_najeegilani_voicetyping_Native_##name

static double now(void) {
    struct ts t = {0, 0};
    clock_gettime(1 /* CLOCK_MONOTONIC */, &t);
    return (double)t.sec + (double)t.nsec * 1e-9;
}

static void fail(JNIEnv *env, const char *msg) {
    jclass c = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (c != NULL) (*env)->ThrowNew(env, c, msg);
}

static jbyteArray bytes(JNIEnv *env, const char *s) {
    if (s == NULL) return NULL;
    jsize n = (jsize)strlen(s);
    jbyteArray a = (*env)->NewByteArray(env, n);
    if (a != NULL) (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *)s);
    return a;
}

// Pins the calling thread (and the worker threads tinyasr starts from it) to the cores in mask.
F(void, pin)(JNIEnv *env, jclass c, jlong mask) {
    unsigned long m = (unsigned long)mask;
    if (m != 0) sched_setaffinity(0, sizeof m, &m);
}

F(jlong, load)(JNIEnv *env, jclass c, jstring asr, jstring vad, jint threads) {
    char err[512] = "";
    const char *a = (*env)->GetStringUTFChars(env, asr, NULL);
    if (a == NULL) return 0;
    const char *v = (*env)->GetStringUTFChars(env, vad, NULL);
    if (v == NULL) { (*env)->ReleaseStringUTFChars(env, asr, a); return 0; }
    tinyasr_models *m = tinyasr_load_file(a, v, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, asr, a);
    (*env)->ReleaseStringUTFChars(env, vad, v);
    if (m == NULL) { fail(env, err); return 0; }
    tinyasr_set_threads(m, threads > 0 ? (uint32_t)threads : 1);
    return (jlong)m;
}

F(void, free)(JNIEnv *env, jclass c, jlong m) { tinyasr_free((tinyasr_models *)m); }

F(jlong, begin)(JNIEnv *env, jclass c, jlong m, jstring lang, jboolean lowCpu) {
    char err[512] = "";
    const char *l = (*env)->GetStringUTFChars(env, lang, NULL);
    if (l == NULL) return 0;
    tinyasr_session *s = tinyasr_session_new((const tinyasr_models *)m, l, now, 0, lowCpu ? 1 : 0, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, lang, l);
    if (s == NULL) fail(env, err);
    return (jlong)s;
}

F(jbyteArray, push)(JNIEnv *env, jclass c, jlong s, jfloatArray pcm, jint n) {
    if (n < 0 || n > (*env)->GetArrayLength(env, pcm)) { fail(env, "bad length"); return NULL; }
    jfloat *p = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (p == NULL) return NULL;
    const char *r = tinyasr_session_push((tinyasr_session *)s, p, (size_t)n);
    (*env)->ReleaseFloatArrayElements(env, pcm, p, JNI_ABORT);
    return bytes(env, r);
}

F(jbyteArray, finish)(JNIEnv *env, jclass c, jlong s) { return bytes(env, tinyasr_session_finish((tinyasr_session *)s)); }

F(void, end)(JNIEnv *env, jclass c, jlong s) { tinyasr_session_free((tinyasr_session *)s); }
