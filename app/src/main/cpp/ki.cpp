// Optionale KI-Tiefe fürs Porträt (9a5a9c6a, Olaf 25.10.: ncnn, Modell nur vom Nutzer, nur lokal). Ein ncnn-Netz je
// geladenem Modell; gerechnet wird auf den großen Kernen (Michelle, LiKiProbe am g84: 364² 486 ms auf 2 großen Kernen,
// 874 ms auf 4 Fäden, Vulkan auf dem Adreno 619 3,9 s – darum ohne Vulkan gebaut).
#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <string>
#include "net.h"
#include "cpu.h"

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "LiCam-Tempo", __VA_ARGS__)

static std::string text(JNIEnv* env, jstring s) {
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string r(c);
    env->ReleaseStringUTFChars(s, c);
    return r;
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_veritasx1_licam_camera_KiTiefe_laden(JNIEnv* env, jclass, jstring param, jstring bin) {
    auto* net = new ncnn::Net();
    net->opt.use_vulkan_compute = false;
    net->opt.use_fp16_packed = true;
    net->opt.use_fp16_storage = true;
    net->opt.use_fp16_arithmetic = true;
    net->opt.num_threads = 2;
    if (net->load_param(text(env, param).c_str()) != 0 || net->load_model(text(env, bin).c_str()) != 0) {
        LOG("KI-Tiefe: Modell nicht geladen");
        delete net;
        return 0;
    }
    return reinterpret_cast<jlong>(net);
}

/** rgb: CHW (3 × hoehe × breite), schon normiert. Schreibt die Ausgabe (breite × hoehe) nach [aus]; false bei Fehler. */
extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_veritasx1_licam_camera_KiTiefe_rechnen(JNIEnv* env, jclass, jlong zeiger, jfloatArray rgb, jint breite, jint hoehe, jfloatArray aus,
                                                       jint kerne, jint faeden) {
    auto* net = reinterpret_cast<ncnn::Net*>(zeiger);
    if (net == nullptr) return JNI_FALSE;
    // kerne: 0 alle, 1 nur kleine, 2 nur große. Allein waren die großen am schnellsten (486 ms); neben der
    // Stereorechnung nahmen sie ihr aber die großen Kerne weg (Michelle 0.8.83: Querausgleich 88 → 396 ms)
    ncnn::set_cpu_powersave(kerne);
    net->opt.num_threads = faeden > 0 ? faeden : ncnn::get_cpu_count();
    ncnn::Mat eingang(breite, hoehe, 3);
    jfloat* daten = env->GetFloatArrayElements(rgb, nullptr);
    const int n = breite * hoehe;
    for (int c = 0; c < 3; c++) std::copy(daten + c * n, daten + (c + 1) * n, eingang.channel(c).row(0));
    env->ReleaseFloatArrayElements(rgb, daten, JNI_ABORT);
    ncnn::Extractor ex = net->create_extractor();
    ncnn::Mat ergebnis;
    if (ex.input("in0", eingang) != 0 || ex.extract("out0", ergebnis) != 0) return JNI_FALSE;
    if (ergebnis.w * ergebnis.h != n) {
        LOG("KI: Ausgabe %d × %d statt %d × %d", ergebnis.w, ergebnis.h, breite, hoehe);
        return JNI_FALSE;
    }
    env->SetFloatArrayRegion(aus, 0, n, (const float*) ergebnis.channel(0).row(0));
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_veritasx1_licam_camera_KiTiefe_freigeben(JNIEnv*, jclass, jlong zeiger) {
    delete reinterpret_cast<ncnn::Net*>(zeiger);
}
