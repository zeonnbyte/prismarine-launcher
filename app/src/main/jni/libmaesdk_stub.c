/*
 * libmaesdk_stub.c — Stub bypass MAE SDK untuk Prismarine Launcher (armeabi-v7a)
 *
 * Ganti libmaesdk.so asli dengan file ini supaya:
 *   1. Constructor (.init_array) tidak jalan -> tidak ada SIGILL dari instruksi
 *      ARMv7 yang tidak didukung prosesor perangkat ini (Samsung A13 Helio G85)
 *   2. JNI_OnLoad tetap return versi valid supaya JNI tidak error
 *   3. Semua simbol yang di-refer library lain (libminecraftpe.so dll.) tetap
 *      tersedia sebagai no-op supaya linker tidak gagal resolve simbol
 *
 * Compile: lihat CMakeLists.txt
 */

#include <jni.h>

/* ------------------------------------------------------------------ */
/*  JNI_OnLoad — wajib return versi valid                              */
/* ------------------------------------------------------------------ */
JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved)
{
    (void)vm; (void)reserved;
    return JNI_VERSION_1_6;
}

/* ------------------------------------------------------------------ */
/*  JNI_OnUnload — kosong                                              */
/* ------------------------------------------------------------------ */
JNIEXPORT void JNI_OnUnload(JavaVM *vm, void *reserved)
{
    (void)vm; (void)reserved;
}
