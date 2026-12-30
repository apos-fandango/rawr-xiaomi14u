// Rawr Doom: the bridge between the app and the engine. GPL-2.0-or-later.
#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include "doomgeneric.h"
#include "rd_game.h"
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "RawrDoom", __VA_ARGS__)
#define FN(name) Java_com_rawr_doom_Engine_##name

// The game's clock stands still while the game is paused.
static uint64_t run_ms, last_ms;
static uint64_t mono(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1000ull + t.tv_nsec / 1000000; }
void DG_Init(void) {}
void DG_DrawFrame(void) {}
void DG_SleepMs(uint32_t ms) { usleep(ms * 1000); }
uint32_t DG_GetTicksMs(void) { uint64_t n = mono(), d = n - last_ms; if (d > 100) d = 100; run_ms += d; last_ms = n; return (uint32_t)run_ms; }
int DG_GetKey(int *pressed, unsigned char *key) { return 0; }
void DG_SetWindowTitle(const char *t) {}

static char error_path[512];
static void on_error(const char *m) { LOG("engine error: %s", m); FILE *f = fopen(error_path, "w"); if (f) { fputs(m, f); fclose(f); } }

JNIEXPORT void JNICALL FN(start)(JNIEnv *e, jobject o, jstring wad, jstring dir)
{
    const char *w = (*e)->GetStringUTFChars(e, wad, 0), *d = (*e)->GetStringUTFChars(e, dir, 0);
    snprintf(error_path, sizeof error_path, "%s/last_error.txt", d); if (chdir(d)) LOG("chdir failed");
    last_ms = mono(); rd_SetErrorHandler(on_error); rd_Start(w); LOG("engine started");
    (*e)->ReleaseStringUTFChars(e, wad, w); (*e)->ReleaseStringUTFChars(e, dir, d);
}
JNIEXPORT void JNICALL FN(input)(JNIEnv *e, jobject o, jfloat f, jfloat s, jfloat turn, jboolean focus, jboolean hold) { rd_Input(f, s, turn, focus, hold); }
JNIEXPORT void JNICALL FN(shoot)(JNIEnv *e, jobject o) { rd_Shoot(); }
JNIEXPORT void JNICALL FN(nextCamera)(JNIEnv *e, jobject o, jint d) { rd_NextCamera(d); }
JNIEXPORT void JNICALL FN(selectCamera)(JNIEnv *e, jobject o, jint s) { rd_SelectCamera(s); }
JNIEXPORT void JNICALL FN(map)(JNIEnv *e, jobject o, jint open) { rd_ToggleMap(open); }
JNIEXPORT void JNICALL FN(test)(JNIEnv *e, jobject o, jint what) { rd_Test(what); }
JNIEXPORT void JNICALL FN(restart)(JNIEnv *e, jobject o) { rd_Restart(); }
JNIEXPORT jint JNICALL FN(step)(JNIEnv *e, jobject o) { return rd_Frame(); }
JNIEXPORT void JNICALL FN(draw)(JNIEnv *e, jobject o, jobject bmp)
{
    AndroidBitmapInfo i; void *p; if (AndroidBitmap_getInfo(e, bmp, &i) || i.width != 320 || i.height != 200 || AndroidBitmap_lockPixels(e, bmp, &p)) return;
    for (int y = 0; y < 200; y++) { uint32_t *d = (uint32_t *)((char *)p + y * i.stride), *s = (uint32_t *)DG_ScreenBuffer + y * 320; for (int x = 0; x < 320; x++) { uint32_t c = s[x]; d[x] = 0xff000000u | (c & 0xff) << 16 | (c & 0xff00) | (c >> 16 & 0xff); } }
    AndroidBitmap_unlockPixels(e, bmp);
}
JNIEXPORT void JNICALL FN(startLevel)(JNIEnv *e, jobject o, jint level, jboolean keep) { rd_StartLevel(level, keep); }
JNIEXPORT void JNICALL FN(setDifficulty)(JNIEnv *e, jobject o, jint d) { rd_SetDifficulty(d); }
JNIEXPORT void JNICALL FN(state)(JNIEnv *e, jobject o, jintArray a)
{
    rd_state_t s; rd_GetState(&s); jint v[15] = { s.caught, s.total, s.battery, s.film, s.camera, s.owned, s.state, s.seconds, s.locked, s.photos, s.map, s.level, s.need, s.pictures, s.hits }; (*e)->SetIntArrayRegion(e, a, 0, 15, v);
}
JNIEXPORT jboolean JNICALL FN(picture)(JNIEnv *e, jobject o, jint n, jobject bmp)
{
    const uint32_t *s = rd_Picture(n); AndroidBitmapInfo i; void *p; if (!s || AndroidBitmap_getInfo(e, bmp, &i) || i.width != RD_ALBUM_W || i.height != RD_ALBUM_H || AndroidBitmap_lockPixels(e, bmp, &p)) return 0;
    for (int y = 0; y < RD_ALBUM_H; y++) { uint32_t *d = (uint32_t *)((char *)p + y * i.stride); for (int x = 0; x < RD_ALBUM_W; x++) { uint32_t c = s[y * RD_ALBUM_W + x]; d[x] = 0xff000000u | (c & 0xff) << 16 | (c & 0xff00) | (c >> 16 & 0xff); } }
    AndroidBitmap_unlockPixels(e, bmp); return 1;
}
// 0 = nothing, else id | volume << 8 | left-right << 16
JNIEXPORT jint JNICALL FN(sound)(JNIEnv *e, jobject o) { int v = 0, s = 0, id = rd_PollSound(&v, &s); return id ? id | (v & 255) << 8 | (s & 255) << 16 : 0; }
