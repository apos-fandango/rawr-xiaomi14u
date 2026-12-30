// Rawr Doom: the photo game on top of doomgeneric. GPL-2.0-or-later, see LICENSE.
#ifndef RD_GAME_H
#define RD_GAME_H
#include <stdint.h>
// called by the engine
#ifdef __D_STATE__
void rd_BuildTiccmd(ticcmd_t *cmd);
#endif
void rd_SetupInfo(void);
void rd_DrawCamera(void);
void rd_Sound(int sfx, int volume, int sep);
void rd_Fatal(const char *msg);
int rd_MapOpen(void);
void rd_SawPlace(int subsector);
// called by the app
enum { RD_CAMERAS = 7, RD_LEVELS = 3, RD_ALBUM = 40, RD_ALBUM_W = 96, RD_ALBUM_H = 72 };
typedef struct {
    int caught, total, battery, film, camera, owned;
    int state;                       // 0 playing, 1 battery empty, 2 level finished
    int seconds, locked, photos, x, y, angle, map, level, need, pictures, hits;
} rd_state_t;
enum { RD_SND_SHUTTER=1, RD_SND_PHONE, RD_SND_WIDE, RD_SND_BURST, RD_SND_RAWR1, RD_SND_RAWR2, RD_SND_RAWR3, RD_SND_TRIKE1, RD_SND_TRIKE2, RD_SND_CAUGHT, RD_SND_BUMP, RD_SND_PICKUP, RD_SND_EMPTY, RD_SND_WON, RD_SND_LOCK, RD_SND_GATE, RD_SND_RAWR4, RD_SND_PAPER,
       RD_SND_LONG, RD_SND_PTERO, RD_SND_DOOR, RD_SND_FLASHGUN, RD_SND_VIEWOPEN, RD_SND_VIEWSHUT };
void rd_Start(const char *wad);
void rd_Input(float forward, float side, float turn_degrees, int focus, int fire_held);
void rd_Shoot(void);                 // one photo
void rd_NextCamera(int dir);
void rd_SelectCamera(int slot);      // 0 phone, 1 0.5x, 2 1x, 3 5x, 4 burst, 5 flash gun, 6 view camera
void rd_ToggleMap(int open);         // 1 open, 0 close, -1 switch
void rd_Test(int what);              // only for automatic tests: 1 = all cameras with film, 2 = the level is finished
void rd_Restart(void);               // this level again, with what you had when it began
void rd_StartLevel(int level, int keep);   // 1..3; keep = take your cameras and film along
void rd_SetDifficulty(int d);        // 0 easy, 1 normal, 2 hard
int  rd_Frame(void);                 // runs the game up to now, draws into DG_ScreenBuffer, returns the game step
void rd_GetState(rd_state_t *s);
const uint32_t *rd_Picture(int i);   // a photo of this level, RD_ALBUM_W x RD_ALBUM_H, 0x00RRGGBB
int  rd_PollSound(int *volume, int *sep);
void rd_SetErrorHandler(void (*fn)(const char *));
#endif
