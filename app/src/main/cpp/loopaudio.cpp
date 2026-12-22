// LOOP - entrada/salida de audio de baja latencia con Oboe (AAudio/OpenSL ES).
//
// Una sola corriente de salida con callback de datos y una de entrada que se lee sin bloquear
// dentro de ese mismo callback ("full duplex"): así entrada y salida avanzan al mismo ritmo.
// En cada callback se llama al motor Java (EngineCore) a través de NativeAudio.onAudio(n).
// El hilo de audio se engancha a la JVM una sola vez y no reserva memoria.

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>  // antes de Oboe: algunos de sus headers usan memset sin incluirlo

#include <jni.h>
#include <oboe/Oboe.h>
#include <android/log.h>
#include <pthread.h>

#include <memory>
#include <mutex>
#include <string>

#define TAG "LOOP"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

constexpr int32_t kMaxChunk = 1024;  // debe coincidir con el largo de los arreglos de NativeAudio.java

JavaVM *gVm = nullptr;
pthread_key_t gDetachKey;
pthread_once_t gKeyOnce = PTHREAD_ONCE_INIT;

void detachThread(void *) {
    if (gVm != nullptr) gVm->DetachCurrentThread();
}

void makeKey() { pthread_key_create(&gDetachKey, detachThread); }

JNIEnv *attachThisThread() {
    JNIEnv *env = nullptr;
    if (gVm == nullptr) return nullptr;
    if (gVm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_OK) return env;
    pthread_once(&gKeyOnce, makeKey);
#ifdef __ANDROID__
    if (gVm->AttachCurrentThread(&env, nullptr) != JNI_OK) return nullptr;
#else
    if (gVm->AttachCurrentThread(reinterpret_cast<void **>(&env), nullptr) != JNI_OK) return nullptr;
#endif
    // Al terminar el hilo, el destructor de la clave lo desengancha de la JVM.
    pthread_setspecific(gDetachKey, env);
    return env;
}

class Duplex final : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    ~Duplex() override { stop(); }

    // Devuelve "" si arrancó bien, o un mensaje de error.
    std::string start(JNIEnv *env, jobject owner, jint sampleRate, jboolean exclusive,
                      jshortArray inArr, jshortArray outArr) {
        stop();
        env->GetJavaVM(&gVm);
        owner_ = env->NewGlobalRef(owner);
        inArr_ = static_cast<jshortArray>(env->NewGlobalRef(inArr));
        outArr_ = static_cast<jshortArray>(env->NewGlobalRef(outArr));
        jclass cls = env->GetObjectClass(owner);
        onAudio_ = env->GetMethodID(cls, "onAudio", "(I)V");
        if (onAudio_ == nullptr) { releaseRefs(env); return "No se encontró NativeAudio.onAudio"; }

        disconnected_ = false;
        failed_ = false;
        firstCallback_ = true;
        lastXruns_ = 0;

        const oboe::SharingMode sharing = exclusive ? oboe::SharingMode::Exclusive : oboe::SharingMode::Shared;
        // La entrada "sin procesar" evita el control automático de ganancia y los filtros de voz.
        const oboe::InputPreset presets[] = {oboe::InputPreset::Unprocessed, oboe::InputPreset::VoiceRecognition,
                                             oboe::InputPreset::Generic};
        oboe::Result r = oboe::Result::ErrorInternal;
        for (oboe::InputPreset preset : presets) {
            oboe::AudioStreamBuilder b;
            b.setDirection(oboe::Direction::Input)
                    ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
                    ->setSharingMode(sharing)
                    ->setFormat(oboe::AudioFormat::I16)
                    ->setChannelCount(oboe::ChannelCount::Mono)
                    ->setSampleRate(sampleRate)
                    ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
                    ->setFormatConversionAllowed(true)
                    ->setChannelConversionAllowed(true)
                    ->setInputPreset(preset);
            r = b.openStream(in_);
            if (r == oboe::Result::OK) break;
            LOGE("Entrada: no abrió con preset %d: %s", static_cast<int>(preset), oboe::convertToText(r));
        }
        if (r != oboe::Result::OK) { releaseRefs(env); return std::string("No se pudo abrir el micrófono: ") + oboe::convertToText(r); }

        oboe::AudioStreamBuilder ob;
        ob.setDirection(oboe::Direction::Output)
                ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
                ->setSharingMode(sharing)
                ->setFormat(oboe::AudioFormat::I16)
                ->setChannelCount(oboe::ChannelCount::Mono)
                ->setSampleRate(sampleRate)
                ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
                ->setFormatConversionAllowed(true)
                ->setChannelConversionAllowed(true)
                ->setUsage(oboe::Usage::Media)
                ->setContentType(oboe::ContentType::Music)
                ->setDataCallback(this)
                ->setErrorCallback(this);
        r = ob.openStream(out_);
        if (r != oboe::Result::OK) {
            in_->close(); in_.reset(); releaseRefs(env);
            return std::string("No se pudo abrir la salida de audio: ") + oboe::convertToText(r);
        }
        burst_ = out_->getFramesPerBurst();
        capacity_ = out_->getBufferCapacityInFrames();
        out_->setBufferSizeInFrames(std::min(capacity_, burst_ * 2));

        r = in_->requestStart();
        if (r == oboe::Result::OK) r = out_->requestStart();
        if (r != oboe::Result::OK) {
            stop();
            return std::string("No se pudo iniciar el audio: ") + oboe::convertToText(r);
        }
        LOGI("Oboe: %d Hz, ráfaga %d, buffer %d, API %s, salida %s, entrada %s", out_->getSampleRate(), burst_,
             out_->getBufferSizeInFrames(), oboe::convertToText(out_->getAudioApi()),
             oboe::convertToText(out_->getSharingMode()), oboe::convertToText(in_->getSharingMode()));
        return "";
    }

    void stop() {
        if (out_) { out_->requestStop(); }
        if (in_) { in_->requestStop(); }
        if (out_) { out_->close(); out_.reset(); }
        if (in_) { in_->close(); in_.reset(); }
        // Ya no corre ningún callback: se pueden soltar las referencias.
        if (owner_ != nullptr && gVm != nullptr) {
            JNIEnv *env = nullptr;
            bool attached = false;
            if (gVm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) {
#ifdef __ANDROID__
                attached = gVm->AttachCurrentThread(&env, nullptr) == JNI_OK;
#else
                attached = gVm->AttachCurrentThread(reinterpret_cast<void **>(&env), nullptr) == JNI_OK;
#endif
            }
            if (env != nullptr) releaseRefs(env);
            if (attached) gVm->DetachCurrentThread();
        }
    }

    // {sampleRate, ráfaga, buffer, salidaExclusiva, entradaExclusiva, usaAAudio, latenciaSalidaUs, xruns}
    void info(jint *v) {
        for (int i = 0; i < 8; i++) v[i] = -1;
        if (!out_ || !in_) return;
        v[0] = out_->getSampleRate();
        v[1] = out_->getFramesPerBurst();
        v[2] = out_->getBufferSizeInFrames();
        v[3] = out_->getSharingMode() == oboe::SharingMode::Exclusive ? 1 : 0;
        v[4] = in_->getSharingMode() == oboe::SharingMode::Exclusive ? 1 : 0;
        v[5] = out_->getAudioApi() == oboe::AudioApi::AAudio ? 1 : 0;
        auto lat = out_->calculateLatencyMillis();
        if (lat.error() == oboe::Result::OK) v[6] = static_cast<jint>(lat.value() * 1000.0);
        auto xr = out_->getXRunCount();
        if (xr.error() == oboe::Result::OK) v[7] = xr.value();
    }

    bool disconnected() const { return disconnected_.load() || failed_.load(); }

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream *, void *audioData, int32_t numFrames) override {
        if (env_ == nullptr) {
            env_ = attachThisThread();
            if (env_ == nullptr) { failed_ = true; std::memset(audioData, 0, numFrames * sizeof(int16_t)); return oboe::DataCallbackResult::Stop; }
        }
        auto *out = static_cast<int16_t *>(audioData);

        if (firstCallback_) {  // descartar lo que se haya acumulado en la entrada antes de empezar
            firstCallback_ = false;
            for (int i = 0; i < 16; i++) {
                auto r = in_->read(inBuf_, kMaxChunk, 0);
                if (r.error() != oboe::Result::OK || r.value() <= 0) break;
            }
        }

        int32_t done = 0;
        while (done < numFrames) {
            const int32_t n = std::min(kMaxChunk, numFrames - done);
            int32_t got = 0;
            auto r = in_->read(inBuf_, n, 0);  // sin esperar: si no hay datos, queda silencio
            if (r.error() == oboe::Result::OK) got = r.value();
            if (got < n) std::memset(inBuf_ + got, 0, (n - got) * sizeof(int16_t));

            env_->SetShortArrayRegion(inArr_, 0, n, inBuf_);
            env_->CallVoidMethod(owner_, onAudio_, static_cast<jint>(n));
            if (env_->ExceptionCheck()) {
                env_->ExceptionClear();
                failed_ = true;
                std::memset(out + done, 0, n * sizeof(int16_t));
            } else {
                env_->GetShortArrayRegion(outArr_, 0, n, out + done);
            }
            done += n;
        }

        // Si hubo cortes, se agranda el buffer de a una ráfaga (más latencia, pero sin chasquidos).
        auto xr = out_->getXRunCount();
        if (xr.error() == oboe::Result::OK && xr.value() > lastXruns_) {
            lastXruns_ = xr.value();
            int32_t cur = out_->getBufferSizeInFrames();
            if (cur < capacity_) out_->setBufferSizeInFrames(std::min(capacity_, cur + burst_));
        }
        return failed_ ? oboe::DataCallbackResult::Stop : oboe::DataCallbackResult::Continue;
    }

    void onErrorAfterClose(oboe::AudioStream *, oboe::Result) override { disconnected_ = true; }

private:
    void releaseRefs(JNIEnv *env) {
        if (owner_ != nullptr) { env->DeleteGlobalRef(owner_); owner_ = nullptr; }
        if (inArr_ != nullptr) { env->DeleteGlobalRef(inArr_); inArr_ = nullptr; }
        if (outArr_ != nullptr) { env->DeleteGlobalRef(outArr_); outArr_ = nullptr; }
    }

    std::shared_ptr<oboe::AudioStream> in_, out_;
    jobject owner_ = nullptr;
    jshortArray inArr_ = nullptr, outArr_ = nullptr;
    jmethodID onAudio_ = nullptr;
    JNIEnv *env_ = nullptr;  // solo lo usa el hilo de audio
    int16_t inBuf_[kMaxChunk];
    int32_t burst_ = 0, capacity_ = 0, lastXruns_ = 0;
    bool firstCallback_ = true;
    std::atomic<bool> disconnected_{false}, failed_{false};
};

std::mutex gMutex;
std::unique_ptr<Duplex> gDuplex;

}  // namespace

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *) {
    gVm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT jstring JNICALL Java_com_loop_app_NativeAudio_nStart(JNIEnv *env, jobject thiz, jint sampleRate,
                                                               jboolean exclusive, jshortArray inArr,
                                                               jshortArray outArr) {
    std::lock_guard<std::mutex> lock(gMutex);
    gDuplex = std::make_unique<Duplex>();
    std::string err = gDuplex->start(env, thiz, sampleRate, exclusive, inArr, outArr);
    if (!err.empty()) {
        gDuplex.reset();
        return env->NewStringUTF(err.c_str());
    }
    return nullptr;
}

JNIEXPORT void JNICALL Java_com_loop_app_NativeAudio_nStop(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(gMutex);
    gDuplex.reset();
}

JNIEXPORT jintArray JNICALL Java_com_loop_app_NativeAudio_nGetInfo(JNIEnv *env, jobject) {
    jint v[8];
    {
        std::lock_guard<std::mutex> lock(gMutex);
        if (!gDuplex) { for (int i = 0; i < 8; i++) v[i] = -1; }
        else gDuplex->info(v);
    }
    jintArray arr = env->NewIntArray(8);
    env->SetIntArrayRegion(arr, 0, 8, v);
    return arr;
}

JNIEXPORT jboolean JNICALL Java_com_loop_app_NativeAudio_nNeedsRestart(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(gMutex);
    return gDuplex && gDuplex->disconnected() ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
