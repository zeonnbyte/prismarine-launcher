/*
 * libpairipcore_stub.c — Stub bypass PairIP untuk Prismarine Launcher (armeabi-v7a)
 *
 * Ganti libpairipcore.so asli dengan file ini supaya:
 *   1. JNI_OnLoad registrasi VMRunner.executeVM → return null (cek lisensi dilewati)
 *   2. ExecuteProgram return null (tidak crash)
 *   3. Tidak ada thread async yang crash di strlen setelah timeout
 *
 * Compile: lihat build.sh
 */

#include <jni.h>
#include <stdlib.h>

/* ------------------------------------------------------------------ */
/*  Native method: com.pairip.VMRunner.executeVM([B[Ljava/lang/Object;) */
/* ------------------------------------------------------------------ */
static jobject JNICALL stub_executeVM(JNIEnv *env, jclass clazz,
                                       jbyteArray bArr, jobjectArray objArr)
{
    /* Return null = VMRunner.job selesai tanpa error, pairip dianggap "lolos" */
    (void)env; (void)clazz; (void)bArr; (void)objArr;
    return NULL;
}

/* ------------------------------------------------------------------ */
/*  ExecuteProgram — exported symbol yang sama dengan VMRunner native  */
/* ------------------------------------------------------------------ */
JNIEXPORT jobject ExecuteProgram(JNIEnv *env, jclass clazz,
                                  jbyteArray bArr, jobjectArray objArr)
{
    (void)env; (void)clazz; (void)bArr; (void)objArr;
    return NULL;
}

/* ------------------------------------------------------------------ */
/*  JNI_OnLoad — wajib return versi valid + daftarkan native method    */
/* ------------------------------------------------------------------ */
JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved)
{
    (void)reserved;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK)
        return JNI_ERR;

    jclass clazz = (*env)->FindClass(env, "com/pairip/VMRunner");
    if (clazz == NULL) {
        /* Class belum dimuat — tidak apa-apa, clear exception dan lanjut */
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return JNI_VERSION_1_6;
    }

    static const JNINativeMethod methods[] = {
        {
            "executeVM",
            "([B[Ljava/lang/Object;)Ljava/lang/Object;",
            (void *)stub_executeVM
        }
    };

    (*env)->RegisterNatives(env, clazz, methods,
                            sizeof(methods) / sizeof(methods[0]));
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);

    (*env)->DeleteLocalRef(env, clazz);
    return JNI_VERSION_1_6;
}

/* ------------------------------------------------------------------ */
/*  JNI_OnUnload — kosong, tidak perlu cleanup                         */
/* ------------------------------------------------------------------ */
JNIEXPORT void JNI_OnUnload(JavaVM *vm, void *reserved)
{
    (void)vm; (void)reserved;
}
