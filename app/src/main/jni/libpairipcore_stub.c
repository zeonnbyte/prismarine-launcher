/*
 * libpairipcore_stub.c — Stub bypass PairIP untuk Prismarine Launcher (armeabi-v7a)
 *
 * Ganti libpairipcore.so asli dengan file ini supaya:
 *   1. JNI_OnLoad registrasi VMRunner.executeVM → return null (cek lisensi dilewati)
 *   2. ExecuteProgram return null (tidak crash)
 *   3. Tidak ada thread async yang crash di strlen setelah timeout
 *
 * V0.0.46: tambah runCtorsSafe() — jalankan .init_array sebuah .so (misal
 * libmaesdk.so yang DT_INIT_ARRAY-nya sudah dihapus dari dynamic section supaya
 * linker tidak otomatis memanggilnya) SATU PER SATU secara manual, dibungkus
 * sigsetjmp supaya constructor yang crash (SIGSEGV/SIGILL/SIGBUS) di-skip dan
 * lanjut ke constructor berikutnya, bukan semuanya dibatalkan.
 *
 * Alasan ini bisa dilakukan: linker Android tetap memproses relokasi (REL/RELA)
 * untuk SEMUA alamat yang disebut di tabel relokasi, termasuk isi .init_array,
 * TERLEPAS dari apakah DT_INIT_ARRAY ada di dynamic section atau tidak. Jadi
 * walau linker tidak otomatis memanggilnya, pointer fungsi yang sudah di-relokasi
 * (alamat asli + base load library) tetap ada di memori pada alamat
 * base+sh_addr(.init_array). Kita baca sh_addr/sh_size section itu langsung
 * dari file ELF (bukan dari dynamic section yang sudah dihapus), cari base
 * load library lewat dl_iterate_phdr, lalu panggil tiap pointer satu-satu.
 *
 * Compile: lihat build.sh
 */

#include <jni.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#include <stdint.h>
#include <setjmp.h>
#include <signal.h>
#include <link.h>
#include <dlfcn.h>
#include <android/log.h>

#define LOGTAG "pairip_stub"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOGTAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOGTAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOGTAG, __VA_ARGS__)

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
/*  runCtorsSafe: cari .init_array sebuah .so dari file ELF-nya, jalankan     */
/*  tiap pointer satu-satu, skip yang bikin SIGSEGV/SIGILL/SIGBUS.            */
/* ------------------------------------------------------------------ */
typedef struct { const char *want; uintptr_t base; int found; } FindCtx;

static int phdr_cb(struct dl_phdr_info *info, size_t size, void *data)
{
    (void)size;
    FindCtx *ctx = (FindCtx *)data;
    if (info->dlpi_name && strstr(info->dlpi_name, ctx->want)) {
        ctx->base = (uintptr_t) info->dlpi_addr;
        ctx->found = 1;
        return 1;
    }
    return 0;
}

static uintptr_t find_module_base(const char *name)
{
    FindCtx ctx = { name, 0, 0 };
    dl_iterate_phdr(phdr_cb, &ctx);
    return ctx.found ? ctx.base : 0;
}

/* Baca section header ELF32 untuk cari ".init_array" -> sh_addr, sh_size. */
static int find_init_array_section(const char *path, uintptr_t *out_addr, size_t *out_size)
{
    FILE *f = fopen(path, "rb");
    if (!f) { LOGE("runCtorsSafe: fopen %s gagal", path); return 0; }

    unsigned char eh[52];
    if (fread(eh, 1, sizeof(eh), f) != sizeof(eh) || eh[0] != 0x7f
        || eh[1] != 'E' || eh[2] != 'L' || eh[3] != 'F' || eh[4] != 1 /* ELFCLASS32 */) {
        LOGE("runCtorsSafe: bukan ELF32 valid: %s", path);
        fclose(f);
        return 0;
    }
    uint32_t shoff = *(uint32_t *)(eh + 0x20);
    uint16_t shentsize = *(uint16_t *)(eh + 0x2e);
    uint16_t shnum = *(uint16_t *)(eh + 0x30);
    uint16_t shstrndx = *(uint16_t *)(eh + 0x32);

    if (shoff == 0 || shnum == 0) {
        LOGE("runCtorsSafe: tidak ada section header di %s", path);
        fclose(f);
        return 0;
    }

    /* baca semua section header */
    unsigned char *shdrs = (unsigned char *) malloc((size_t) shentsize * shnum);
    if (!shdrs) { fclose(f); return 0; }
    fseek(f, shoff, SEEK_SET);
    if (fread(shdrs, shentsize, shnum, f) != shnum) {
        LOGE("runCtorsSafe: baca section headers gagal");
        free(shdrs);
        fclose(f);
        return 0;
    }

    /* baca string table nama section */
    unsigned char *strtab_hdr = shdrs + (size_t) shstrndx * shentsize;
    uint32_t strtab_off = *(uint32_t *)(strtab_hdr + 0x10);
    uint32_t strtab_size = *(uint32_t *)(strtab_hdr + 0x14);
    char *strtab = (char *) malloc(strtab_size);
    if (!strtab) { free(shdrs); fclose(f); return 0; }
    fseek(f, strtab_off, SEEK_SET);
    if (fread(strtab, 1, strtab_size, f) != strtab_size) {
        LOGE("runCtorsSafe: baca strtab gagal");
        free(strtab); free(shdrs); fclose(f);
        return 0;
    }

    int ok = 0;
    for (int i = 0; i < shnum; i++) {
        unsigned char *sh = shdrs + (size_t) i * shentsize;
        uint32_t name_off = *(uint32_t *)(sh + 0x00);
        if (name_off >= strtab_size) continue;
        if (strcmp(strtab + name_off, ".init_array") == 0) {
            uint32_t sh_addr = *(uint32_t *)(sh + 0x0c);
            uint32_t sh_size = *(uint32_t *)(sh + 0x14);
            *out_addr = (uintptr_t) sh_addr;
            *out_size = (size_t) sh_size;
            ok = 1;
            break;
        }
    }

    free(strtab);
    free(shdrs);
    fclose(f);
    return ok;
}

typedef void (*ctor_fn)(void);

static sigjmp_buf ctor_jmpbuf;
static volatile sig_atomic_t ctor_in_progress = 0;

static void ctor_sig_handler(int sig)
{
    if (ctor_in_progress) {
        ctor_in_progress = 0;
        siglongjmp(ctor_jmpbuf, sig);
    }
    /* Crash di luar zona terlindungi -> jangan ditelan, biar tombstone normal jalan */
    signal(sig, SIG_DFL);
    raise(sig);
}

JNIEXPORT jint JNICALL
Java_com_prismarine_launcher_MinecraftLoader_runCtorsSafe(JNIEnv *env, jclass clazz, jstring jpath)
{
    (void)clazz;
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    if (!path) return -1;

    uintptr_t iaddr = 0; size_t isize = 0;
    if (!find_init_array_section(path, &iaddr, &isize)) {
        (*env)->ReleaseStringUTFChars(env, jpath, path);
        return -2;
    }
    uintptr_t base = find_module_base(path);
    if (base == 0) {
        LOGE("runCtorsSafe: base module %s tidak ketemu (belum di-load?)", path);
        (*env)->ReleaseStringUTFChars(env, jpath, path);
        return -3;
    }

    int count = (int) (isize / sizeof(uintptr_t));
    LOGI("runCtorsSafe: %s base=%p init_array @ +0x%lx (%d entri)",
         path, (void *) base, (unsigned long) iaddr, count);
    (*env)->ReleaseStringUTFChars(env, jpath, path);

    uintptr_t *arr = (uintptr_t *) (base + iaddr);

    struct sigaction sa, old_segv, old_ill, old_bus;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = ctor_sig_handler;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = SA_NODEFER;
    sigaction(SIGSEGV, &sa, &old_segv);
    sigaction(SIGILL, &sa, &old_ill);
    sigaction(SIGBUS, &sa, &old_bus);

    int ok = 0, skipped = 0;
    for (int i = 0; i < count; i++) {
        uintptr_t fnval = arr[i];
        if (fnval == 0 || fnval == (uintptr_t) -1) continue;
        ctor_fn fn = (ctor_fn) fnval;
        ctor_in_progress = 1;
        int sig = sigsetjmp(ctor_jmpbuf, 1);
        if (sig == 0) {
            fn();
            ctor_in_progress = 0;
            ok++;
        } else {
            skipped++;
            LOGW("runCtorsSafe: ctor[%d] @ %p crash sig=%d, di-skip", i, (void *) fnval, sig);
        }
    }

    sigaction(SIGSEGV, &old_segv, NULL);
    sigaction(SIGILL, &old_ill, NULL);
    sigaction(SIGBUS, &old_bus, NULL);
    LOGI("runCtorsSafe selesai: ok=%d skip=%d total=%d", ok, skipped, count);
    return ok;
}

/* ------------------------------------------------------------------ */
/*  dlopenOnly: load .so lewat dlopen() mentah, BUKAN System.load/     */
/*  Runtime.nativeLoad. ART secara otomatis mencari dan memanggil      */
/*  JNI_OnLoad setiap kali lib di-load lewat System.load/nativeLoad    */
/*  (di art::JavaVMExt::LoadNativeLibrary), terlepas dari .init_array. */
/*  Untuk lib seperti libPlayFabMultiplayer.so yang JNI_OnLoad-nya     */
/*  sendiri crash (butuh state yang belum siap), dlopen() polos tidak */
/*  pernah memanggil JNI_OnLoad otomatis -> aman dari crash itu.       */
/*  Constructor (.init_array) tetap dijalankan manual lewat            */
/*  runCtorsSafe() setelah ini, seperti biasa.                         */
/* ------------------------------------------------------------------ */
JNIEXPORT jint JNICALL
Java_com_prismarine_launcher_MinecraftLoader_dlopenOnly(JNIEnv *env, jclass clazz, jstring jpath)
{
    (void)clazz;
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    if (!path) return 0;
    void *h = dlopen(path, RTLD_NOW);
    if (!h) {
        LOGE("dlopenOnly: dlopen %s gagal: %s", path, dlerror());
    } else {
        LOGI("dlopenOnly: %s OK (handle=%p)", path, h);
    }
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    return h != NULL ? 1 : 0;
}

/* ------------------------------------------------------------------ */
/*  JNI_OnLoad — wajib return versi valid + daftarkan native method    */
/* ------------------------------------------------------------------ */
JNIEXPORT jint JNICALL Java_com_prismarine_launcher_MinecraftLoader_callJniOnLoadSafe(JNIEnv *env, jclass clazz, jstring jpath, jstring jsym);

JNIEXPORT jstring JNICALL Java_com_prismarine_launcher_MinecraftLoader_jniFaultInfo(JNIEnv *env, jclass clazz);
JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved)
{
    (void)reserved;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK)
        return JNI_ERR;

    jclass vmr = (*env)->FindClass(env, "com/pairip/VMRunner");
    if (vmr != NULL) {
        static const JNINativeMethod methods[] = {
            {
                "executeVM",
                "([B[Ljava/lang/Object;)Ljava/lang/Object;",
                (void *)stub_executeVM
            }
        };
        (*env)->RegisterNatives(env, vmr, methods, 1);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        (*env)->DeleteLocalRef(env, vmr);
    } else if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
    }

    jclass loader = (*env)->FindClass(env, "com/prismarine/launcher/MinecraftLoader");
    if (loader != NULL) {
        static const JNINativeMethod lmethods[] = {
            {
                "runCtorsSafe",
                "(Ljava/lang/String;)I",
                (void *) Java_com_prismarine_launcher_MinecraftLoader_runCtorsSafe
            },
            {
                "dlopenOnly",
                "(Ljava/lang/String;)I",
                (void *) Java_com_prismarine_launcher_MinecraftLoader_dlopenOnly
            },
            {
                "callJniOnLoadSafe",
                "(Ljava/lang/String;Ljava/lang/String;)I",
                (void *) Java_com_prismarine_launcher_MinecraftLoader_callJniOnLoadSafe
            },
            {
                "jniFaultInfo",
                "()Ljava/lang/String;",
                (void *) Java_com_prismarine_launcher_MinecraftLoader_jniFaultInfo
            }
        };
        (*env)->RegisterNatives(env, loader, lmethods, 4);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        (*env)->DeleteLocalRef(env, loader);
    } else if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
    }

    return JNI_VERSION_1_6;
}

/* ------------------------------------------------------------------ */
/*  JNI_OnUnload — kosong, tidak perlu cleanup                         */
/* ------------------------------------------------------------------ */
JNIEXPORT void JNI_OnUnload(JavaVM *vm, void *reserved)
{
    (void)vm; (void)reserved;
}

static int find_dynsym_value(const char *path, const char *want, uintptr_t *out);

static void jni_sig_handler(int sig, siginfo_t *si, void *ctx);
typedef jint (*jni_onload_fn)(JavaVM *, void *);

JNIEXPORT jint JNICALL
Java_com_prismarine_launcher_MinecraftLoader_callJniOnLoadSafe(JNIEnv *env, jclass clazz,
                                                              jstring jpath, jstring jsym)
{
    (void)clazz;
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    if (!path) return -1;
    const char *sym = (*env)->GetStringUTFChars(env, jsym, NULL);
    if (!sym) { (*env)->ReleaseStringUTFChars(env, jpath, path); return -1; }

    jint result;
    void *h = dlopen(path, RTLD_NOW | RTLD_NOLOAD);
    if (!h) {
        LOGE("callJniOnLoadSafe: %s belum ke-load", path);
        result = -2;
    } else {
        jni_onload_fn fn = NULL; uintptr_t off = 0, base = find_module_base(path); if (base && find_dynsym_value(path, sym, &off)) fn = (jni_onload_fn) (base + off);
        JavaVM *vm = NULL;
        (*env)->GetJavaVM(env, &vm);
        if (!fn || !vm) {
            LOGE("callJniOnLoadSafe: simbol %s tidak ada di %s", sym, path);
            result = -3;
        } else {
            struct sigaction sa, old_segv, old_ill, old_bus;
            memset(&sa, 0, sizeof(sa));
            sa.sa_sigaction = jni_sig_handler;
            sigemptyset(&sa.sa_mask);
            sa.sa_flags = SA_NODEFER | SA_SIGINFO;
            sigaction(SIGSEGV, &sa, &old_segv);
            sigaction(SIGILL, &sa, &old_ill);
            sigaction(SIGBUS, &sa, &old_bus);

            ctor_in_progress = 1;
            int sig = sigsetjmp(ctor_jmpbuf, 1);
            if (sig == 0) {
                result = fn(vm, NULL);
                ctor_in_progress = 0;
                LOGI("callJniOnLoadSafe: %s -> 0x%x", sym, (unsigned) result);
            } else {
                result = -(100 + sig);
                LOGW("callJniOnLoadSafe: %s crash sig=%d, di-skip", sym, sig);
            }

            sigaction(SIGSEGV, &old_segv, NULL);
            sigaction(SIGILL, &old_ill, NULL);
            sigaction(SIGBUS, &old_bus, NULL);
            if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        }
    }
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    (*env)->ReleaseStringUTFChars(env, jsym, sym);
    return result;
}

/* Cari simbol di .dynsym lewat section header (dlsym gagal karena hash table lama) */
static int find_dynsym_value(const char *path, const char *want, uintptr_t *out)
{
    FILE *f = fopen(path, "rb");
    if (!f) return 0;
    unsigned char eh[52];
    if (fread(eh, 1, sizeof(eh), f) != sizeof(eh) || eh[0] != 0x7f || eh[1] != 'E'
        || eh[2] != 'L' || eh[3] != 'F' || eh[4] != 1) { fclose(f); return 0; }
    uint32_t shoff = *(uint32_t *)(eh + 0x20);
    uint16_t shentsize = *(uint16_t *)(eh + 0x2e);
    uint16_t shnum = *(uint16_t *)(eh + 0x30);
    if (shoff == 0 || shnum == 0) { fclose(f); return 0; }
    unsigned char *shdrs = (unsigned char *) malloc((size_t) shentsize * shnum);
    if (!shdrs) { fclose(f); return 0; }
    fseek(f, shoff, SEEK_SET);
    if (fread(shdrs, shentsize, shnum, f) != shnum) { free(shdrs); fclose(f); return 0; }

    int ok = 0;
    for (int i = 0; i < shnum && !ok; i++) {
        unsigned char *sh = shdrs + (size_t) i * shentsize;
        if (*(uint32_t *)(sh + 0x04) != 11) continue; /* SHT_DYNSYM */
        uint32_t symoff = *(uint32_t *)(sh + 0x10);
        uint32_t symsz = *(uint32_t *)(sh + 0x14);
        uint32_t link = *(uint32_t *)(sh + 0x18);
        uint32_t entsz = *(uint32_t *)(sh + 0x24);
        if (link >= shnum || entsz < 16) continue;
        unsigned char *st = shdrs + (size_t) link * shentsize;
        uint32_t stroff = *(uint32_t *)(st + 0x10);
        uint32_t strsz = *(uint32_t *)(st + 0x14);
        char *strs = (char *) malloc(strsz + 1);
        unsigned char *syms = (unsigned char *) malloc(symsz);
        if (strs && syms) {
            fseek(f, stroff, SEEK_SET);
            int r1 = fread(strs, 1, strsz, f) == strsz;
            fseek(f, symoff, SEEK_SET);
            int r2 = fread(syms, 1, symsz, f) == symsz;
            if (r1 && r2) {
                strs[strsz] = 0;
                for (uint32_t k = 0; k < symsz / entsz; k++) {
                    unsigned char *sy = syms + (size_t) k * entsz;
                    uint32_t nm = *(uint32_t *)(sy + 0);
                    uint32_t val = *(uint32_t *)(sy + 4);
                    if (nm < strsz && val && strcmp(strs + nm, want) == 0) {
                        *out = (uintptr_t) val;
                        ok = 1;
                        break;
                    }
                }
            }
        }
        free(strs);
        free(syms);
    }
    free(shdrs);
    fclose(f);
    return ok;
}

static volatile uintptr_t jni_f_addr, jni_f_pc, jni_f_lr;

static void jni_sig_handler(int sig, siginfo_t *si, void *ctx)
{
    if (ctor_in_progress) {
        jni_f_addr = (uintptr_t) si->si_addr;
#ifdef __arm__
        ucontext_t *uc = (ucontext_t *) ctx;
        jni_f_pc = uc->uc_mcontext.arm_pc;
        jni_f_lr = uc->uc_mcontext.arm_lr;
#else
        (void)ctx;
#endif
        ctor_in_progress = 0;
        siglongjmp(ctor_jmpbuf, sig);
    }
    signal(sig, SIG_DFL);
    raise(sig);
}

static void fmt_addr(char *out, size_t n, uintptr_t a)
{
    Dl_info d;
    if (a && dladdr((void *) a, &d) && d.dli_fname) {
        const char *s = strrchr(d.dli_fname, '/');
        snprintf(out, n, "%p=%s+0x%lx", (void *) a, s ? s + 1 : d.dli_fname,
                 (unsigned long) (a - (uintptr_t) d.dli_fbase));
    } else {
        snprintf(out, n, "%p", (void *) a);
    }
}

JNIEXPORT jstring JNICALL
Java_com_prismarine_launcher_MinecraftLoader_jniFaultInfo(JNIEnv *env, jclass clazz)
{
    (void)clazz;
    char a[96], b[96], buf[320];
    fmt_addr(a, sizeof(a), jni_f_pc);
    fmt_addr(b, sizeof(b), jni_f_lr);
    snprintf(buf, sizeof(buf), "fault=%p pc=%s lr=%s", (void *) jni_f_addr, a, b);
    return (*env)->NewStringUTF(env, buf);
}

/* ==== V0.0.114: jalankan DT_INIT libmaesdk dgn ExecuteProgram ASLI ==== */
/* Offset utk MC 1.26.66.1: DT_INIT=0x41d000, slot=0x41b000, blob=0x41d058 */
#include <link.h>
#include <setjmp.h>
#include <signal.h>
#include <string.h>
#include <stdint.h>
#include <sys/mman.h>
typedef struct { const char *path; uintptr_t base; } pp_find_t;
static int pp_cb(struct dl_phdr_info *i, size_t sz, void *d) {
    pp_find_t *f = (pp_find_t *) d;
    if (i->dlpi_name && strstr(i->dlpi_name, f->path)) { f->base = i->dlpi_addr; return 1; }
    return 0;
}
static sigjmp_buf pp_jb;
static void pp_sig(int s) { (void) s; siglongjmp(pp_jb, 1); }
JNIEXPORT jint JNICALL Java_com_prismarine_launcher_MinecraftLoader_runPairipInit(
        JNIEnv *env, jclass clazz, jstring jmaesdk, jstring jreal) {
    const char *maesdk = (*env)->GetStringUTFChars(env, jmaesdk, 0);
    const char *real = (*env)->GetStringUTFChars(env, jreal, 0);
    int rc = 1;
    pp_find_t f; f.path = maesdk; f.base = 0;
    dl_iterate_phdr(pp_cb, &f);
    if (!f.base) { rc = -1; goto out; }
    void *h = dlopen(real, RTLD_NOW | RTLD_LOCAL);
    if (!h) { rc = -2; goto out; }
    void *fn = dlsym(h, "ExecuteProgram");
    if (!fn) { rc = -3; goto out; }
    if (memcmp((void *) (f.base + 0x41d058), "JinKyaHO4fByu61b", 16) != 0) { rc = -6; goto out; }
    void **slot = (void **) (f.base + 0x41b000);
    uintptr_t page = ((uintptr_t) slot) & ~(uintptr_t) 0xfff;
    if (mprotect((void *) page, 0x1000, PROT_READ | PROT_WRITE) != 0) { rc = -4; goto out; }
    *slot = fn;
    struct sigaction sa, o1, o2, o3;
    memset(&sa, 0, sizeof sa);
    sa.sa_handler = pp_sig; sa.sa_flags = SA_NODEFER; sigemptyset(&sa.sa_mask);
    sigaction(SIGSEGV, &sa, &o1); sigaction(SIGBUS, &sa, &o2); sigaction(SIGILL, &sa, &o3);
    if (sigsetjmp(pp_jb, 1) == 0) {
        ((void (*)(void)) (f.base + 0x41d000))();
    } else {
        rc = -5;
    }
    sigaction(SIGSEGV, &o1, 0); sigaction(SIGBUS, &o2, 0); sigaction(SIGILL, &o3, 0);
out:
    (*env)->ReleaseStringUTFChars(env, jmaesdk, maesdk);
    (*env)->ReleaseStringUTFChars(env, jreal, real);
    return rc;
}
