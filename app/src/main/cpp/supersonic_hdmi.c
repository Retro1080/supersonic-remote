/*
 * supersonic_hdmi.c - JNI framebuffer blitter for HTC Supersonic /dev/graphics/fb1
 *
 * Uses the verified SiI902x activation sequence:
 *   1. HDMI_SET_MODE(1) (presentation mode)
 *   2. HDMI_ENABLE(0x03040601) (HTC magic constant; calls hdmi_pre_change)
 *   3. FBIOPUT_VSCREENINFO with FB_ACTIVATE_NOW | FB_ACTIVATE_FORCE
 *      (triggers hdmifb_set_par -> hdmi_post_change to unmute & send AVI InfoFrames)
 *   4. Double-buffered RGB565 blit + FBIOPAN_DISPLAY
 */

#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/fb.h>
#include <pthread.h>
#include <stdint.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>

#define LOG_TAG "SupersonicHdmi"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

/* HTC Supersonic HDMI ioctls (include/linux/htc_hdmi.h) */
#define HDMI_IOCTL_MAGIC        'h'
#define HDMI_SET_MODE           _IOW(HDMI_IOCTL_MAGIC, 1, unsigned)
#define HDMI_GET_MODE           _IOR(HDMI_IOCTL_MAGIC, 2, unsigned)
#define HDMI_DISABLE            _IOW(HDMI_IOCTL_MAGIC, 3, unsigned)
#define HDMI_ENABLE             _IOW(HDMI_IOCTL_MAGIC, 4, unsigned)
#define HDMI_GET_STATE          _IOR(HDMI_IOCTL_MAGIC, 5, unsigned)
#define HDMI_CABLE_STAT         _IOR(HDMI_IOCTL_MAGIC, 7, unsigned)
#define HDMI_ENABLE_MAGIC       0x03040601u

#define HDMI_FB_DEV             "/dev/graphics/fb1"

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static int g_fd = -1;
static void *g_map = NULL;
static size_t g_smem_len = 0;
static struct fb_var_screeninfo g_var;
static int g_width = 0;
static int g_height = 0;
static int g_stride_px = 0;
static int g_double_buffered = 0;
static int g_back_buf = 0;

static void close_locked(void) {
    if (g_fd >= 0) {
        unsigned val = 0;
        if (ioctl(g_fd, HDMI_DISABLE, &val) < 0) {
            LOGW("HDMI_DISABLE failed: %s", strerror(errno));
        }
    }
    if (g_map != NULL && g_map != MAP_FAILED) {
        munmap(g_map, g_smem_len);
    }
    if (g_fd >= 0) {
        close(g_fd);
    }
    g_fd = -1;
    g_map = NULL;
    g_smem_len = 0;
    g_width = 0;
    g_height = 0;
    g_stride_px = 0;
    g_double_buffered = 0;
    g_back_buf = 0;
}

JNIEXPORT jboolean JNICALL
Java_com_supersonic_remote_hdmi_HdmiFramebuffer_nativeIsCableConnected(
        JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    pthread_mutex_lock(&g_lock);
    int fd = g_fd;
    int opened_temp = 0;
    if (fd < 0) {
        fd = open(HDMI_FB_DEV, O_RDWR);
        if (fd < 0) {
            fd = open(HDMI_FB_DEV, O_RDONLY);
        }
        if (fd < 0) {
            pthread_mutex_unlock(&g_lock);
            return JNI_FALSE;
        }
        opened_temp = 1;
    }

    unsigned cable = 0;
    int rc = ioctl(fd, HDMI_CABLE_STAT, &cable);
    if (opened_temp) {
        close(fd);
    }
    pthread_mutex_unlock(&g_lock);
    return (rc == 0 && cable != 0) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jintArray JNICALL
Java_com_supersonic_remote_hdmi_HdmiFramebuffer_nativeOpen(
        JNIEnv *env, jclass clazz, jint reqWidth, jint reqHeight) {
    (void)clazz;
    pthread_mutex_lock(&g_lock);
    close_locked();

    int fd = open(HDMI_FB_DEV, O_RDWR);
    if (fd < 0) {
        LOGE("open(%s) failed: %s", HDMI_FB_DEV, strerror(errno));
        pthread_mutex_unlock(&g_lock);
        return NULL;
    }

    struct fb_fix_screeninfo fix;
    struct fb_var_screeninfo var;
    if (ioctl(fd, FBIOGET_FSCREENINFO, &fix) < 0 ||
        ioctl(fd, FBIOGET_VSCREENINFO, &var) < 0) {
        LOGE("FBIOGET_*SCREENINFO failed: %s", strerror(errno));
        close(fd);
        pthread_mutex_unlock(&g_lock);
        return NULL;
    }

    /* 1. Presentation mode so fb1 owns its dedicated framebuffer */
    unsigned pres_mode = 1;
    if (ioctl(fd, HDMI_SET_MODE, &pres_mode) < 0) {
        LOGW("HDMI_SET_MODE(1) failed: %s", strerror(errno));
    }

    /* 2. Enable HDMI with HTC magic constant (calls hdmi_pre_change / AV mute) */
    unsigned magic = HDMI_ENABLE_MAGIC;
    if (ioctl(fd, HDMI_ENABLE, &magic) < 0) {
        LOGW("HDMI_ENABLE failed: %s", strerror(errno));
    }

    /* 3. Force set_par AFTER HDMI_ENABLE so hdmi_post_change unmutes SiI902x */
    if (reqWidth > 0 && reqHeight > 0) {
        var.xres = (uint32_t)reqWidth;
        var.yres = (uint32_t)reqHeight;
        var.xres_virtual = (uint32_t)reqWidth;
        var.yres_virtual = (uint32_t)(reqHeight * 2);
    }
    var.bits_per_pixel = 16;
    var.yoffset = 0;
    var.activate = FB_ACTIVATE_NOW | FB_ACTIVATE_FORCE;
    if (ioctl(fd, FBIOPUT_VSCREENINFO, &var) < 0) {
        LOGW("FBIOPUT_VSCREENINFO(%ux%u) failed: %s", var.xres, var.yres, strerror(errno));
    } else {
        ioctl(fd, FBIOGET_FSCREENINFO, &fix);
        ioctl(fd, FBIOGET_VSCREENINFO, &var);
    }

    void *map = mmap(NULL, fix.smem_len, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (map == MAP_FAILED) {
        LOGE("mmap(smem_len=%u) failed: %s", fix.smem_len, strerror(errno));
        unsigned val = 0;
        ioctl(fd, HDMI_DISABLE, &val);
        close(fd);
        pthread_mutex_unlock(&g_lock);
        return NULL;
    }

    int w = (int)var.xres;
    int h = (int)var.yres;
    int stride_px = (fix.line_length > 0) ? (int)(fix.line_length / 2) : w;
    size_t frame_bytes = (size_t)stride_px * (size_t)h * 2u;

    /* Clear framebuffer to pure black and pan to buffer 0 */
    memset(map, 0, fix.smem_len);
    var.yoffset = 0;
    ioctl(fd, FBIOPAN_DISPLAY, &var);

    g_fd = fd;
    g_map = map;
    g_smem_len = fix.smem_len;
    g_var = var;
    g_width = w;
    g_height = h;
    g_stride_px = stride_px;
    g_double_buffered = (frame_bytes > 0 && fix.smem_len >= frame_bytes * 2u) ? 1 : 0;
    g_back_buf = g_double_buffered ? 1 : 0;

    LOGI("Opened HDMI fb1: %dx%d stride=%d smem=%u doubleBuf=%d",
         w, h, stride_px, fix.smem_len, g_double_buffered);

    jint dims[3] = { w, h, stride_px };
    jintArray out = (*env)->NewIntArray(env, 3);
    if (out != NULL) {
        (*env)->SetIntArrayRegion(env, out, 0, 3, dims);
    }
    pthread_mutex_unlock(&g_lock);
    return out;
}

JNIEXPORT jboolean JNICALL
Java_com_supersonic_remote_hdmi_HdmiFramebuffer_nativeBlitRgb565(
        JNIEnv *env, jclass clazz, jobject directBuf, jint srcWidth, jint srcHeight) {
    (void)clazz;
    if (directBuf == NULL || srcWidth <= 0 || srcHeight <= 0) {
        return JNI_FALSE;
    }

    uint8_t *src = (uint8_t *)(*env)->GetDirectBufferAddress(env, directBuf);
    jlong cap = (*env)->GetDirectBufferCapacity(env, directBuf);
    size_t needed = (size_t)srcWidth * (size_t)srcHeight * 2u;
    if (src == NULL || cap < (jlong)needed) {
        return JNI_FALSE;
    }

    pthread_mutex_lock(&g_lock);
    if (g_fd < 0 || g_map == NULL || g_width <= 0 || g_height <= 0) {
        pthread_mutex_unlock(&g_lock);
        return JNI_FALSE;
    }

    size_t frame_bytes = (size_t)g_stride_px * (size_t)g_height * 2u;
    int buf_idx = g_double_buffered ? g_back_buf : 0;
    uint8_t *dst = (uint8_t *)g_map + (size_t)buf_idx * frame_bytes;

    if (srcWidth == g_stride_px && srcHeight == g_height) {
        memcpy(dst, src, frame_bytes);
    } else {
        int copy_w = (srcWidth < g_width) ? srcWidth : g_width;
        int copy_h = (srcHeight < g_height) ? srcHeight : g_height;
        size_t copy_row_bytes = (size_t)copy_w * 2u;
        size_t src_row_bytes = (size_t)srcWidth * 2u;
        size_t dst_row_bytes = (size_t)g_stride_px * 2u;
        if (copy_w < g_width || copy_h < g_height) {
            memset(dst, 0, frame_bytes);
        }
        for (int y = 0; y < copy_h; y++) {
            memcpy(dst + (size_t)y * dst_row_bytes,
                   src + (size_t)y * src_row_bytes,
                   copy_row_bytes);
        }
    }

    g_var.yoffset = (uint32_t)(buf_idx * g_height);
    int rc = ioctl(g_fd, FBIOPAN_DISPLAY, &g_var);
    if (rc < 0) {
        LOGW("FBIOPAN_DISPLAY failed: %s", strerror(errno));
    }
    if (g_double_buffered) {
        g_back_buf = 1 - g_back_buf;
    }

    pthread_mutex_unlock(&g_lock);
    return (rc == 0) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_supersonic_remote_hdmi_HdmiFramebuffer_nativeClose(
        JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    pthread_mutex_lock(&g_lock);
    close_locked();
    LOGI("Closed HDMI fb1");
    pthread_mutex_unlock(&g_lock);
}
