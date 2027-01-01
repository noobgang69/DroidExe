#include <android/log.h>
#include <android/native_window_jni.h>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#define TAG "DroidExeX11"

namespace {
std::mutex g_window_mutex;
ANativeWindow* g_active_window = nullptr;
std::atomic<int> g_shm_width{1280};
std::atomic<int> g_shm_height{720};
std::atomic<bool> g_frame_running{false};
} // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeBindSurface(
    JNIEnv* env, jobject /* thiz */, jobject surface, jint width, jint height) {
    std::lock_guard<std::mutex> lock(g_window_mutex);
    if (g_active_window) {
        ANativeWindow_release(g_active_window);
        g_active_window = nullptr;
    }
    if (surface != nullptr) {
        g_active_window = ANativeWindow_fromSurface(env, surface);
        if (g_active_window) {
            ANativeWindow_setBuffersGeometry(
                g_active_window, width, height, WINDOW_FORMAT_RGBA_8888);
            g_shm_width.store(width);
            g_shm_height.store(height);
            g_frame_running.store(true);
            __android_log_print(ANDROID_LOG_INFO, TAG,
                                "Bound ANativeWindow %dx%d", width, height);
        }
    } else {
        g_frame_running.store(false);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeBlitFrame(
    JNIEnv* env, jobject /* thiz */, jobject direct_rgba_buffer, jint src_width, jint src_height) {
    if (!direct_rgba_buffer || !g_frame_running.load()) return;
    auto* src = static_cast<uint8_t*>(env->GetDirectBufferAddress(direct_rgba_buffer));
    if (!src) return;

    std::lock_guard<std::mutex> lock(g_window_mutex);
    if (!g_active_window) return;

    ANativeWindow_Buffer out{};
    if (ANativeWindow_lock(g_active_window, &out, nullptr) != 0) return;

    const int copy_h = (src_height < out.height) ? src_height : out.height;
    const int copy_w_bytes = ((src_width < out.width) ? src_width : out.width) * 4;
    auto* dst = static_cast<uint8_t*>(out.bits);
    const int dst_stride_bytes = out.stride * 4;
    const int src_stride_bytes = src_width * 4;

    for (int y = 0; y < copy_h; ++y) {
        std::memcpy(dst + y * dst_stride_bytes, src + y * src_stride_bytes, copy_w_bytes);
    }
    ANativeWindow_unlockAndPost(g_active_window);
}
