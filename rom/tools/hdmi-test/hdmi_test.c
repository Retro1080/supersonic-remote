/*
 * hdmi_test.c - Minimal /dev/graphics/fb1 HDMI bring-up test for HTC Supersonic
 *
 * Draws SMPTE-style RGB565 color bars + a centered "HELLO WORLD!" banner
 * directly to the SiI902x HDMI framebuffer (/dev/graphics/fb1).
 *
 * Usage:
 *   hdmi-test [--res 1280x720] [--seconds N]
 *   hdmi-test --status
 *   hdmi-test --off
 */

#include <errno.h>
#include <fcntl.h>
#include <linux/fb.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>

/* HTC Supersonic HDMI ioctls (include/linux/htc_hdmi.h) */
#define HDMI_IOCTL_MAGIC        'h'
#define HDMI_SET_MODE           _IOW(HDMI_IOCTL_MAGIC, 1, unsigned)
#define HDMI_GET_MODE           _IOR(HDMI_IOCTL_MAGIC, 2, unsigned)
#define HDMI_DISABLE            _IOW(HDMI_IOCTL_MAGIC, 3, unsigned)
#define HDMI_ENABLE             _IOW(HDMI_IOCTL_MAGIC, 4, unsigned)
#define HDMI_GET_STATE          _IOR(HDMI_IOCTL_MAGIC, 5, unsigned)
#define HDMI_CABLE_STAT         _IOR(HDMI_IOCTL_MAGIC, 7, unsigned)
#define HDMI_GET_DISPLAY_INFO   _IOR(HDMI_IOCTL_MAGIC, 10, unsigned)

#define HDMI_ENABLE_MAGIC       0x03040601u

struct display_info {
    unsigned int visible_width;
    unsigned int visible_height;
    unsigned int resolution_width;
    unsigned int resolution_height;
};

static volatile sig_atomic_t g_stop = 0;

static void handle_sig(int sig) {
    (void)sig;
    g_stop = 1;
}

static inline uint16_t rgb565(uint8_t r, uint8_t g, uint8_t b) {
    return (uint16_t)(((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3));
}

/* Minimal 5x7 uppercase + digits + punctuation bitmap font (row-major, 5 bits per row). */
struct glyph5x7 {
    char ch;
    uint8_t rows[7];
};

static const struct glyph5x7 kFont[] = {
    {' ', {0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00}},
    {'!', {0x04, 0x04, 0x04, 0x04, 0x04, 0x00, 0x04}},
    {'-', {0x00, 0x00, 0x00, 0x1F, 0x00, 0x00, 0x00}},
    {'.', {0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x04}},
    {':', {0x00, 0x04, 0x00, 0x00, 0x00, 0x04, 0x00}},
    {'0', {0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E}},
    {'1', {0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E}},
    {'2', {0x0E, 0x11, 0x01, 0x02, 0x04, 0x08, 0x1F}},
    {'3', {0x1F, 0x02, 0x04, 0x02, 0x01, 0x11, 0x0E}},
    {'4', {0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02}},
    {'5', {0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E}},
    {'6', {0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E}},
    {'7', {0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08}},
    {'8', {0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E}},
    {'9', {0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C}},
    {'A', {0x0E, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11}},
    {'B', {0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E}},
    {'C', {0x0E, 0x11, 0x10, 0x10, 0x10, 0x11, 0x0E}},
    {'D', {0x1C, 0x12, 0x11, 0x11, 0x11, 0x12, 0x1C}},
    {'E', {0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F}},
    {'F', {0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x10}},
    {'G', {0x0E, 0x11, 0x10, 0x17, 0x11, 0x11, 0x0F}},
    {'H', {0x11, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11}},
    {'I', {0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E}},
    {'K', {0x11, 0x12, 0x14, 0x18, 0x14, 0x12, 0x11}},
    {'L', {0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F}},
    {'M', {0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11}},
    {'N', {0x11, 0x19, 0x15, 0x13, 0x11, 0x11, 0x11}},
    {'O', {0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E}},
    {'P', {0x1E, 0x11, 0x11, 0x1E, 0x10, 0x10, 0x10}},
    {'R', {0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11}},
    {'S', {0x0F, 0x10, 0x10, 0x0E, 0x01, 0x01, 0x1E}},
    {'T', {0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04}},
    {'U', {0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E}},
    {'V', {0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04}},
    {'W', {0x11, 0x11, 0x11, 0x15, 0x15, 0x1B, 0x11}},
    {'X', {0x11, 0x11, 0x0A, 0x04, 0x0A, 0x11, 0x11}},
    {'Y', {0x11, 0x11, 0x0A, 0x04, 0x04, 0x04, 0x04}},
};

static const uint8_t *find_glyph(char c) {
    if (c >= 'a' && c <= 'z') c = (char)(c - 'a' + 'A');
    size_t n = sizeof(kFont) / sizeof(kFont[0]);
    for (size_t i = 0; i < n; i++) {
        if (kFont[i].ch == c) return kFont[i].rows;
    }
    return kFont[0].rows;
}

static void fill_rect(uint16_t *fb, int stride_px, int w, int h,
                      int x0, int y0, int rw, int rh, uint16_t color) {
    if (x0 < 0) { rw += x0; x0 = 0; }
    if (y0 < 0) { rh += y0; y0 = 0; }
    if (x0 + rw > w) rw = w - x0;
    if (y0 + rh > h) rh = h - y0;
    if (rw <= 0 || rh <= 0) return;

    for (int y = y0; y < y0 + rh; y++) {
        uint16_t *row = fb + y * stride_px + x0;
        for (int x = 0; x < rw; x++) {
            row[x] = color;
        }
    }
}

static void draw_text_centered(uint16_t *fb, int stride_px, int w, int h,
                               int cy, int scale, const char *text, uint16_t color) {
    int len = (int)strlen(text);
    if (len == 0) return;
    int char_w = 6 * scale;
    int total_w = len * char_w - scale;
    int start_x = (w - total_w) / 2;
    int start_y = cy - (7 * scale) / 2;

    for (int i = 0; i < len; i++) {
        const uint8_t *rows = find_glyph(text[i]);
        int cx = start_x + i * char_w;
        for (int r = 0; r < 7; r++) {
            for (int c = 0; c < 5; c++) {
                if (rows[r] & (1 << (4 - c))) {
                    fill_rect(fb, stride_px, w, h,
                              cx + c * scale, start_y + r * scale,
                              scale, scale, color);
                }
            }
        }
    }
}

static void draw_test_pattern(uint16_t *fb, int stride_px, int w, int h) {
    /* 7 SMPTE-style color bars: White, Yellow, Cyan, Green, Magenta, Red, Blue */
    const uint16_t bars[7] = {
        rgb565(235, 235, 235),
        rgb565(235, 235, 16),
        rgb565(16, 235, 235),
        rgb565(16, 235, 16),
        rgb565(235, 16, 235),
        rgb565(235, 16, 16),
        rgb565(16, 16, 235),
    };

    int top_h = (h * 3) / 4;
    for (int i = 0; i < 7; i++) {
        int x0 = (w * i) / 7;
        int x1 = (w * (i + 1)) / 7;
        fill_rect(fb, stride_px, w, h, x0, 0, x1 - x0, top_h, bars[i]);
    }

    /* Bottom grayscale ramp */
    int bot_h = h - top_h;
    for (int i = 0; i < 8; i++) {
        uint8_t v = (uint8_t)((i * 255) / 7);
        int x0 = (w * i) / 8;
        int x1 = (w * (i + 1)) / 8;
        fill_rect(fb, stride_px, w, h, x0, top_h, x1 - x0, bot_h, rgb565(v, v, v));
    }

    /* Centered dark banner with border */
    int box_w = (w * 3) / 4;
    int box_h = h / 3;
    int bx = (w - box_w) / 2;
    int by = (h - box_h) / 2;
    fill_rect(fb, stride_px, w, h, bx - 4, by - 4, box_w + 8, box_h + 8, rgb565(3, 169, 244));
    fill_rect(fb, stride_px, w, h, bx, by, box_w, box_h, rgb565(15, 17, 21));

    int title_scale = (w >= 1000) ? 8 : 4;
    int sub_scale = (w >= 1000) ? 4 : 2;
    draw_text_centered(fb, stride_px, w, h, by + box_h / 3, title_scale,
                       "HELLO WORLD!", rgb565(241, 245, 249));

    char sub[64];
    snprintf(sub, sizeof(sub), "SUPERSONIC HDMI %dX%d", w, h);
    draw_text_centered(fb, stride_px, w, h, by + (box_h * 2) / 3, sub_scale,
                       sub, rgb565(34, 197, 94));
}

int main(int argc, char **argv) {
    int status_only = 0;
    int disable_only = 0;
    int req_w = 0, req_h = 0;
    int seconds = 0; /* 0 = stay active until Ctrl+C */

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--status") == 0) {
            status_only = 1;
        } else if (strcmp(argv[i], "--off") == 0) {
            disable_only = 1;
        } else if (strcmp(argv[i], "--res") == 0 && i + 1 < argc) {
            if (sscanf(argv[++i], "%dx%d", &req_w, &req_h) != 2) {
                fprintf(stderr, "Invalid --res format (expected WxH, e.g. 1280x720)\n");
                return 2;
            }
        } else if (strcmp(argv[i], "--seconds") == 0 && i + 1 < argc) {
            seconds = atoi(argv[++i]);
        } else {
            fprintf(stderr, "Usage: %s [--res WxH] [--seconds N] [--status] [--off]\n", argv[0]);
            return 2;
        }
    }

    int fd = open("/dev/graphics/fb1", O_RDWR);
    if (fd < 0) {
        fprintf(stderr, "Failed to open /dev/graphics/fb1: %s\n", strerror(errno));
        return 1;
    }

    struct fb_fix_screeninfo fix;
    struct fb_var_screeninfo var;
    if (ioctl(fd, FBIOGET_FSCREENINFO, &fix) < 0 ||
        ioctl(fd, FBIOGET_VSCREENINFO, &var) < 0) {
        fprintf(stderr, "FBIOGET_*SCREENINFO failed: %s\n", strerror(errno));
        close(fd);
        return 1;
    }

    unsigned cable = 0, state = 0, mode = 0;
    int cable_rc = ioctl(fd, HDMI_CABLE_STAT, &cable);
    int state_rc = ioctl(fd, HDMI_GET_STATE, &state);
    int mode_rc = ioctl(fd, HDMI_GET_MODE, &mode);
    struct display_info dinfo;
    memset(&dinfo, 0, sizeof(dinfo));
    int dinfo_rc = ioctl(fd, HDMI_GET_DISPLAY_INFO, &dinfo);

    printf("fb1: id='%s' smem_len=%u line_length=%u\n", fix.id, fix.smem_len, fix.line_length);
    printf("var: %ux%u (virtual %ux%u) bpp=%u yoffset=%u\n",
           var.xres, var.yres, var.xres_virtual, var.yres_virtual,
           var.bits_per_pixel, var.yoffset);
    printf("hdmi: cable=%u (rc=%d) enabled=%u (rc=%d) mode=%u (rc=%d)\n",
           cable, cable_rc, state, state_rc, mode, mode_rc);
    if (dinfo_rc == 0) {
        printf("edid: resolution=%ux%u visible=%ux%umm\n",
               dinfo.resolution_width, dinfo.resolution_height,
               dinfo.visible_width, dinfo.visible_height);
    }

    if (status_only) {
        close(fd);
        return 0;
    }

    if (disable_only) {
        unsigned val = 0;
        int rc = ioctl(fd, HDMI_DISABLE, &val);
        printf("HDMI_DISABLE rc=%d\n", rc);
        close(fd);
        return (rc < 0) ? 1 : 0;
    }

    /* Switch to presentation mode (1 = fb1 owns its own framebuffer) */
    unsigned pres_mode = 1;
    if (ioctl(fd, HDMI_SET_MODE, &pres_mode) < 0) {
        fprintf(stderr, "Warning: HDMI_SET_MODE(1) failed: %s\n", strerror(errno));
    }

    /* Enable HDMI output with HTC magic constant first (this calls hdmi_pre_change / blank) */
    unsigned magic = HDMI_ENABLE_MAGIC;
    if (ioctl(fd, HDMI_ENABLE, &magic) < 0) {
        fprintf(stderr, "HDMI_ENABLE(0x%08x) failed: %s\n", magic, strerror(errno));
    } else {
        printf("HDMI_ENABLE succeeded.\n");
    }

    /*
     * Always invoke FBIOPUT_VSCREENINFO with FB_ACTIVATE_FORCE AFTER HDMI_ENABLE so the
     * kernel runs hdmifb_set_par() -> adjust_timing() -> hdmi_post_change() to unmute
     * the SiI902x transmitter and send AVI InfoFrames.
     */
    if (req_w > 0 && req_h > 0) {
        var.xres = (uint32_t)req_w;
        var.yres = (uint32_t)req_h;
        var.xres_virtual = (uint32_t)req_w;
        var.yres_virtual = (uint32_t)(req_h * 2);
    }
    var.bits_per_pixel = 16;
    var.yoffset = 0;
    var.activate = FB_ACTIVATE_NOW | FB_ACTIVATE_FORCE;
    if (ioctl(fd, FBIOPUT_VSCREENINFO, &var) < 0) {
        fprintf(stderr, "Warning: FBIOPUT_VSCREENINFO(%ux%u) failed: %s\n",
                var.xres, var.yres, strerror(errno));
    } else {
        ioctl(fd, FBIOGET_FSCREENINFO, &fix);
        ioctl(fd, FBIOGET_VSCREENINFO, &var);
        printf("Activated mode -> %ux%u line_length=%u\n", var.xres, var.yres, fix.line_length);
    }

    void *map = mmap(NULL, fix.smem_len, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (map == MAP_FAILED) {
        fprintf(stderr, "mmap(smem_len=%u) failed: %s\n", fix.smem_len, strerror(errno));
        close(fd);
        return 1;
    }

    int w = (int)var.xres;
    int h = (int)var.yres;
    int stride_px = (fix.line_length > 0) ? (int)(fix.line_length / 2) : w;
    uint16_t *fb = (uint16_t *)map;

    draw_test_pattern(fb, stride_px, w, h);

    /* Copy to second buffer too if double-buffered, then pan to trigger DMA */
    size_t frame_bytes = (size_t)stride_px * (size_t)h * 2u;
    if (fix.smem_len >= frame_bytes * 2u) {
        memcpy((uint8_t *)map + frame_bytes, map, frame_bytes);
    }

    var.yoffset = 0;
    if (ioctl(fd, FBIOPAN_DISPLAY, &var) < 0) {
        fprintf(stderr, "FBIOPAN_DISPLAY failed: %s\n", strerror(errno));
    } else {
        printf("Displayed color bars + HELLO WORLD! (%dx%d). ", w, h);
    }

    signal(SIGINT, handle_sig);
    signal(SIGTERM, handle_sig);

    if (seconds > 0) {
        printf("Holding for %d seconds...\n", seconds);
        fflush(stdout);
        for (int i = 0; i < seconds && !g_stop; i++) {
            sleep(1);
        }
        unsigned val = 0;
        ioctl(fd, HDMI_DISABLE, &val);
        printf("HDMI disabled.\n");
    } else {
        printf("Press Ctrl+C to disable HDMI and exit.\n");
        fflush(stdout);
        while (!g_stop) {
            sleep(1);
        }
        unsigned val = 0;
        ioctl(fd, HDMI_DISABLE, &val);
        printf("\nHDMI disabled.\n");
    }

    munmap(map, fix.smem_len);
    close(fd);
    return 0;
}
