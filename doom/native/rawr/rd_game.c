// Rawr Doom: photo game on top of doomgeneric.
// Copyright (C) 2026 Rawr Doom contributors. GPL-2.0-or-later.
// Built on Doom (C) 1993-1996 id Software, Chocolate Doom (C) 2005-2014 Simon Howard, doomgeneric by ozkl.
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "doomdef.h"
#include "doomstat.h"
#include "d_event.h"
#include "d_items.h"
#include "d_main.h"
#include "g_game.h"
#include "i_swap.h"
#include "i_video.h"
#include "info.h"
#include "m_random.h"
#include "p_local.h"
#include "p_spec.h"
#include "r_local.h"
#include "r_sky.h"
#include "s_sound.h"
#include "sounds.h"
#include "st_stuff.h"
#include "v_patch.h"
#include "w_wad.h"
#include "z_zone.h"
#include "doomgeneric.h"
#include "rd_game.h"


extern thinker_t thinkercap; extern lighttable_t *colormaps; extern fixed_t yslope[], distscale[], projection, centerxfrac; extern angle_t xtoviewangle[]; extern int skytexture;
void P_MobjThinker(mobj_t *mobj);
void P_SetPsprite(player_t *player, int position, statenum_t stnum);
void A_FaceTarget(mobj_t *actor); void A_Fall(mobj_t *actor); void A_ReFire(player_t *player, pspdef_t *psp); void A_Look(mobj_t *a); void A_Chase(mobj_t *a);
boolean P_CheckMeleeRange(mobj_t *actor); void R_InitTextureMapping(void);
fixed_t rd_zoomfix = FRACUNIT;                                 // telephoto: how much bigger the view is

#define DEG(a) ((a) * (180.0 / 2147483648.0))                  // signed angle_t to degrees
static float in_fwd, in_side, in_turn; static int in_focus, in_hold, in_shoot, in_weapon = -1;
static int flash, review, locktics, photos, hits, caught_n, wontics, exposing, hard = 1;
static unsigned char caught[64]; static fixed_t caught_x[64], caught_y[64]; static int map_on, map_new;
static mobj_t *locked; static int bump_until, gates, saidtic; static double zoom = 1;
static void (*error_fn)(const char *);

// ------------------------------------------------------------------ the levels
static const struct { const char *pal, *map, *sky, *name; int slot, first, need; char *want; } levels[RD_LEVELS + 1] = { { 0 },
    { "PLAYPAL",  "COLORMAP", "SKY1", "MKNAME1",  1, 0, 18, "THIS GATE WANTS A WIDE LENS." },
    { "PLAYPA2",  "COLORMA2", "SKY2", "MKNAME2",  5, 0, 20, "A LIGHT SENSOR. IT WANTS A FLASH GUN." },
    { "PLAYPA3",  "COLORMA3", "SKY3", "MKNAME3", -1, 8, 24, NULL } };
#define LV (gamemap >= 1 && gamemap <= RD_LEVELS ? gamemap : 1)
static const int slots[RD_CAMERAS] = { wp_fist, wp_shotgun, wp_pistol, wp_plasma, wp_chaingun, wp_missile, wp_bfg };
static struct { int owned, film, bulbs, sheets; } load = { 5, 12, 0, 0 };   // what you start this level with
static const int kit[RD_LEVELS + 1] = { 5, 5, 5 | 2 | 16, 5 | 2 | 16 | 32 | 8 };

// ------------------------------------------------------------------ the dinosaurs
enum { REX, TRIKE, LONGNECK, PTERO };
#define ND 9
static const struct { char *lump; int num, kind, mt, spr; } dinos[ND] = {
    { "DREX", 3004, REX, MT_POSSESSED, SPR_POSS }, { "DTRI", 9, TRIKE, MT_SHOTGUY, SPR_SPOS }, { "DRXB", 5002, REX, MT_TROOP, SPR_TROO }, { "DTRV", 5003, TRIKE, MT_SERGEANT, SPR_SARG },
    { "DLON", 5004, LONGNECK, MT_BRUISER, SPR_BOSS }, { "DPTE", 5005, PTERO, MT_HEAD, SPR_HEAD }, { "DRXS", 5006, REX, MT_CHAINGUY, SPR_CPOS }, { "DLOP", 5007, LONGNECK, MT_KNIGHT, SPR_BOS2 }, { "DPTB", 5008, PTERO, MT_SKULL, SPR_SKUL } };
static const struct { int hp, speed, tics, radius, height, battery, push, see, act, tall; const char *foot; } kinds[4] = {
    { 40, 9, 3, 18, 56, 8, 8, sfx_posit1, sfx_posact, 58, "MKFOOTR" }, { 80, 11, 2, 26, 56, 14, 14, sfx_bgsit1, sfx_bgact, 56, "MKFOOTT" },
    { 120, 9, 4, 30, 92, 12, 18, sfx_sgtsit, sfx_skeact, 96, "MKFOOTL" }, { 40, 13, 2, 20, 40, 5, 4, sfx_cacsit, sfx_vilact, 50, "MKFOOTP" } };
static int which(mobj_t *m) { for (int i = 0; i < ND; i++) if (dinos[i].mt == m->type) return i; return 0; }
#define KIND(m) (dinos[which(m)].kind)

// ------------------------------------------------------------------ sounds: queued for the app
static struct { int id, vol, sep; } q[32]; static int qh, qt;
static void snd(int id, int vol, int sep) { int n = (qh + 1) % 32; if (n == qt) return; q[qh].id = id; q[qh].vol = vol; q[qh].sep = sep; qh = n; }
int rd_PollSound(int *v, int *s) { if (qt == qh) return 0; int id = q[qt].id; *v = q[qt].vol; *s = q[qt].sep; qt = (qt + 1) % 32; return id; }
void rd_Sound(int sfx, int volume, int sep)
{
    int id = 0;
    switch (sfx) {
    case sfx_posit1: id = RD_SND_RAWR1; break; case sfx_posit2: id = RD_SND_RAWR2; break; case sfx_posit3: id = RD_SND_RAWR3; break;
    case sfx_bgsit1: id = (leveltime / 7) & 1 ? RD_SND_RAWR4 : RD_SND_TRIKE1; break; case sfx_bgsit2: id = RD_SND_TRIKE2; break;
    case sfx_posact: id = RD_SND_RAWR2; volume /= 2; break; case sfx_bgact: id = RD_SND_TRIKE2; volume /= 2; break;
    case sfx_doropn: id = RD_SND_GATE; break; case sfx_bdopn: case sfx_bdcls: id = RD_SND_DOOR; volume = volume * 2 / 3; break;
    case sfx_sgtsit: id = RD_SND_LONG; break; case sfx_skeact: id = RD_SND_LONG; volume /= 2; break;
    case sfx_cacsit: id = RD_SND_PTERO; break; case sfx_vilact: id = RD_SND_PTERO; volume /= 2; break;
    case sfx_itemup: case sfx_wpnup: id = RD_SND_PICKUP; break;
    default: return;
    }
    snd(id, volume, sep);
}
void rd_SetErrorHandler(void (*fn)(const char *)) { error_fn = fn; }
void rd_Fatal(const char *msg) { if (error_fn) error_fn(msg); }

// ------------------------------------------------------------------ who is in the picture
static double diff_deg(mobj_t *from, mobj_t *to) { return DEG((double)(int)(R_PointToAngle2(from->x, from->y, to->x, to->y) - from->angle)); }
static double dist_u(mobj_t *a, mobj_t *b) { return hypot((a->x - b->x) / 65536.0, (a->y - b->y) / 65536.0); }
static double half_deg(mobj_t *m, double d) { return atan2(m->radius / 65536.0, d) * 57.29578; }
static int slot_of(player_t *p) { for (int i = 0; i < RD_CAMERAS; i++) if (slots[i] == p->readyweapon) return i; return 0; }
static const int reach[RD_CAMERAS] = { 220, 360, 560, 1500, 480, 340, 900 };   // how far each camera catches
static int sharp(void)                                         // the further away and the darker, the longer focusing takes
{
    if (!locked) return 0;
    player_t *p = &players[consoleplayer]; int s = slot_of(p); double t = 9 + dist_u(p->mo, locked) / (s == 3 ? 62 : 28);
    if (locked->subsector->sector->lightlevel < 140 && s != 2) t *= 1.6;       // the 1x has a flash to help
    return locktics > t * (hard == 0 ? .7 : hard == 2 ? 1.3 : 1);
}
static int is_dino(thinker_t *th) { return th->function.acp1 == (actionf_p1)P_MobjThinker && (((mobj_t *)th)->flags & MF_COUNTKILL) && ((mobj_t *)th)->health > 0; }
#define EACH_MOBJ(th) for (thinker_t *th = thinkercap.next; th != &thinkercap; th = th->next)
static mobj_t *find(mobj_t *me, double maxdeg, double range)
{
    mobj_t *best = NULL; double bs = 1e9;
    EACH_MOBJ(th) {
        if (!is_dino(th)) continue;
        mobj_t *m = (mobj_t *)th; double d = dist_u(me, m), a = fabs(diff_deg(me, m)) - half_deg(m, d);
        if (a < 0) a = 0;
        if (d > range || a > maxdeg) continue;
        double s = a * 12 + d * .25 - (m == locked ? 60 : 0);   // stay with the one in focus
        if (s < bs && P_CheckSight(me, m)) { bs = s; best = m; }
    }
    return best;
}

// ------------------------------------------------------------------ telephoto zoom: the engine's view tables for a narrower view
static void set_zoom(double z)
{
    if (fabs(z - zoom) < .002) return;
    zoom = z; rd_zoomfix = (fixed_t)(z * FRACUNIT); projection = FixedMul(centerxfrac, rd_zoomfix); R_InitTextureMapping();
    for (int i = 0; i < viewheight; i++) { fixed_t dy = abs(((i - viewheight / 2) << FRACBITS) + FRACUNIT / 2); yslope[i] = FixedDiv(projection, dy); }
    for (int i = 0; i < viewwidth; i++) distscale[i] = FixedDiv(FRACUNIT, abs(finecosine[xtoviewangle[i] >> ANGLETOFINESHIFT]));
}

// ------------------------------------------------------------------ controls
void rd_Input(float f, float s, float turn, int focus, int hold) { in_fwd = f; in_side = s; in_turn += turn; in_focus = focus; in_hold = hold; }
void rd_Shoot(void) { in_shoot = 4; }
void rd_SelectCamera(int slot) { if (slot >= 0 && slot < RD_CAMERAS) in_weapon = slots[slot]; }
void rd_NextCamera(int dir)
{
    player_t *p = &players[consoleplayer]; int cur = p->pendingweapon != wp_nochange ? p->pendingweapon : p->readyweapon, i = 0;
    while (i < RD_CAMERAS - 1 && slots[i] != cur) i++;
    for (int k = 0; k < RD_CAMERAS; k++) { i = (i + (dir > 0 ? 1 : RD_CAMERAS - 1)) % RD_CAMERAS; if (p->weaponowned[slots[i]]) break; }
    in_weapon = slots[i];
}
void rd_BuildTiccmd(ticcmd_t *cmd)
{
    player_t *p = &players[consoleplayer]; mobj_t *me = p->mo; double turn = in_turn / zoom; in_turn = 0;
    if (map_on) { in_shoot = 0; in_weapon = -1; return; }
    if (gamestate != GS_LEVEL || !me || p->playerstate != PST_LIVE || wontics) { locked = NULL; return; }
    int s = slot_of(p); double slow = exposing ? .05 : in_focus ? .5 : 1.0; mobj_t *t = NULL;
    if (in_focus && s != 5) {
        t = find(me, 24, reach[s]);
        if (t) { double d = -diff_deg(me, t), pull = d * .2; if (pull > 3.2) pull = 3.2; if (pull < -3.2) pull = -3.2; turn = turn * .6 + pull; }
    }
    int on = t && fabs(diff_deg(me, t)) < 3.0;
    if (on && t == locked) locktics++; else locktics = 0;
    locked = on ? t : NULL;
    static int was; int is = sharp(); if (is && !was) snd(RD_SND_LOCK, 6, 128); was = is;
    cmd->forwardmove = (signed char)(in_fwd * 36 * slow); cmd->sidemove = (signed char)(in_side * 32 * slow);
    cmd->angleturn = (short)(-turn * 182.044);
    if (in_shoot > 0) { cmd->buttons |= BT_ATTACK; in_shoot--; }
    if (s == 4 && in_hold) cmd->buttons |= BT_ATTACK;
    if (in_weapon >= 0) { if (in_weapon != p->readyweapon && p->weaponowned[in_weapon]) cmd->buttons |= BT_CHANGE | (in_weapon << BT_WEAPONSHIFT); in_weapon = -1; }
}

// ------------------------------------------------------------------ the album: every photo that caught someone
static byte scene[320 * 168], shot[90 * 54]; static uint32_t album[RD_ALBUM][RD_ALBUM_W * RD_ALBUM_H]; static int album_n;
const uint32_t *rd_Picture(int i) { return i >= 0 && i < album_n ? album[i] : NULL; }
static void keep_picture(player_t *p, mobj_t *m, int group)
{
    if (album_n >= RD_ALBUM) return;
    double d = dist_u(p->mo, m), a = diff_deg(p->mo, m) / 57.29578, sc = 160 * zoom / (d < 24 ? 24 : d), h = kinds[KIND(m)].tall * sc, cx = 160 - tan(a) * 160 * zoom, cy = 84 - ((m->z - p->viewz) / 65536.0) * sc - h / 2;
    double w = group ? 210 : h * 1.9; if (w < 60) w = 60; if (w > 222) w = 222; double ph = w * RD_ALBUM_H / RD_ALBUM_W;
    if (fabs(a) > 1.2 || group) { cx = 160; cy = 84; } if (cx < w / 2) cx = w / 2; if (cx > 320 - w / 2) cx = 320 - w / 2; if (cy < ph / 2) cy = ph / 2; if (cy > 168 - ph / 2) cy = 168 - ph / 2;
    byte *pal = W_CacheLumpName((char *)levels[LV].pal, PU_CACHE); uint32_t *o = album[album_n++];
    for (int y = 0; y < RD_ALBUM_H; y++) for (int x = 0; x < RD_ALBUM_W; x++) {
        int sx = (int)(cx - w / 2 + (x + .5) * w / RD_ALBUM_W), sy = (int)(cy - ph / 2 + (y + .5) * ph / RD_ALBUM_H); byte *c = pal + 3 * scene[(sy < 0 ? 0 : sy > 167 ? 167 : sy) * 320 + (sx < 0 ? 0 : sx > 319 ? 319 : sx)]; o[y * RD_ALBUM_W + x] = c[0] << 16 | c[1] << 8 | c[2];
    }
}

// ------------------------------------------------------------------ cameras
static void take(mobj_t *me, mobj_t *m, int dmg) { P_DamageMobj(m, NULL, me, dmg); }
static int use(player_t *p, int ammo) { if (p->ammo[ammo] <= 0) { snd(RD_SND_EMPTY, 8, 128); in_shoot = 0; return 0; } p->ammo[ammo]--; photos++; return 1; }
static void one(player_t *p, double deg, int show)
{
    int s = slot_of(p); in_shoot = 0; review = show; mobj_t *m = locked && dist_u(p->mo, locked) < reach[s] ? locked : find(p->mo, deg, reach[s]);
    if (!m) return;
    int dmg = (s == 3 ? 40 : 20) * (sharp() ? 2 : 1);           // a focused picture counts double
    hits++; if (m->health <= dmg) keep_picture(p, m, 0); take(p->mo, m, dmg);
}
static int group(player_t *p, double range, double deg, int dmg)
{
    mobj_t *hit[24], *first = NULL; int n = 0;
    EACH_MOBJ(th) { if (n >= 24) break; if (!is_dino(th)) continue; mobj_t *m = (mobj_t *)th; if (dist_u(p->mo, m) < range && fabs(diff_deg(p->mo, m)) < deg && P_CheckSight(p->mo, m)) hit[n++] = m; }
    for (int i = 0; i < n; i++) if (hit[i]->health <= (hit[i] == locked && sharp() ? dmg * 2 : dmg) && fabs(diff_deg(p->mo, hit[i])) < 40 && !first) first = hit[i];
    if (n) hits++; if (first) keep_picture(p, first, n > 1);
    for (int i = 0; i < n; i++) take(p->mo, hit[i], hit[i] == locked && sharp() ? dmg * 2 : dmg);
    return n;
}
void A_RdPhone(player_t *p, pspdef_t *psp) { photos++; snd(RD_SND_PHONE, 8, 128); one(p, 9, 16); }
void A_RdCamera(player_t *p, pspdef_t *psp) { if (!use(p, am_clip)) return; snd(RD_SND_SHUTTER, 8, 128); flash = 4; p->extralight = 2; P_SetPsprite(p, ps_flash, S_PISTOLFLASH); one(p, 6, 16); }
void A_RdTele(player_t *p, pspdef_t *psp) { if (!use(p, am_clip)) return; snd(RD_SND_SHUTTER, 8, 128); one(p, 4, 22); }
void A_RdWide(player_t *p, pspdef_t *psp) { if (!use(p, am_clip)) return; snd(RD_SND_WIDE, 8, 128); in_shoot = 0; review = 20; group(p, reach[1], 36, 20); }
void A_RdBurst(player_t *p, pspdef_t *psp)
{
    if (!use(p, am_clip)) return;
    snd(RD_SND_BURST, 8, 128); mobj_t *m = locked ? locked : find(p->mo, 7, reach[4]); if (!m) return;
    int dmg = sharp() ? 20 : 10; hits++; if (m->health <= dmg) keep_picture(p, m, 0); take(p->mo, m, dmg);
}
void A_RdFlashGun(player_t *p, pspdef_t *psp) { if (!use(p, am_misl)) return; snd(RD_SND_FLASHGUN, 8, 128); in_shoot = 0; flash = 6; p->extralight = 3; P_SetPsprite(p, ps_flash, S_PISTOLFLASH); group(p, reach[5], 181, 40); }
void A_RdViewOpen(player_t *p, pspdef_t *psp) { in_shoot = 0; if (p->ammo[am_cell] <= 0) return; exposing = 1; snd(RD_SND_VIEWOPEN, 8, 128); }
void A_RdView(player_t *p, pspdef_t *psp) { exposing = 0; if (!use(p, am_cell)) return; snd(RD_SND_VIEWSHUT, 8, 128); review = 34; group(p, reach[6], 44, 200); }

// ------------------------------------------------------------------ what dinosaurs do
void A_RdBump(mobj_t *a)
{
    if (!a->target) return;
    A_FaceTarget(a);
    if (!P_CheckMeleeRange(a) || leveltime < bump_until || wontics) return;
    int k = KIND(a); unsigned an = a->angle >> ANGLETOFINESHIFT; player_t *p = &players[consoleplayer]; bump_until = leveltime + 45;   // one bump at a time
    snd(RD_SND_BUMP, 8, 128); a->reactiontime = 26; a->movecount = 24; a->movedir = ((a->angle + ANG180 + ANG45 / 2) >> 29) & 7;    // then it backs off
    if (k == PTERO && p->ammo[am_clip] > 2) { p->ammo[am_clip] -= 2; p->message = "HEY! IT STOLE SOME FILM!"; }
    P_DamageMobj(a->target, a, a, kinds[k].battery * (hard == 0 ? 3 : hard == 2 ? 7 : 5) * (LV == 1 ? 10 : LV == 2 ? 14 : 16) / 50);
    a->target->momx += FixedMul(kinds[k].push * FRACUNIT, finecosine[an]); a->target->momy += FixedMul(kinds[k].push * FRACUNIT, finesine[an]);
}
void A_RdCaught(mobj_t *a)
{
    if (caught_n < 64) { caught_x[caught_n] = a->x; caught_y[caught_n] = a->y; caught[caught_n++] = which(a); }
    snd(RD_SND_CAUGHT, 8, 128); a->flags |= MF_NOGRAVITY; a->momz = 0;
}
int rd_Notices(mobj_t *a, mobj_t *p) { return dist_u(a, p) < (LV == 1 ? 620 : 740); }
int rd_GivesUp(mobj_t *a)                                       // too far away: back to standing around
{
    if (!a->target || dist_u(a, a->target) < 1150) return 0;
    a->target = NULL; a->threshold = 0; a->state = &states[a->info->spawnstate]; a->tics = 10; a->sprite = a->state->sprite; a->frame = a->state->frame; return 1;
}
int rd_Shy(mobj_t *a) { return a->reactiontime > 0; }          // counts down while it walks
static void st(int s, int sprite, int frame, int tics, actionf_v act, int next) { states[s].sprite = sprite; states[s].frame = frame; states[s].tics = tics; states[s].action.acv = act; states[s].nextstate = next; }
static const struct { char *lump; int num, old, radius, solid; } props[] = {   // lab and city scenery takes the place of old Doom decorations
    { "LTAB", 6001, 31, 28, 1 }, { "EGGT", 6002, 32, 20, 1 }, { "DRUM", 6003, 33, 12, 1 }, { "PLNT", 6004, 37, 12, 1 }, { "LPAL", 6005, 36, 14, 1 }, { "LFER", 6006, 41, 16, 0 }, { "LAMP", 6007, 42, 8, 1 },
    { "TAXI", 6008, 43, 40, 1 }, { "HYDR", 6009, 44, 10, 1 }, { "CONE", 6010, 45, 10, 0 }, { "BINS", 6011, 46, 12, 1 }, { "TREE", 6012, 55, 14, 1 }, { "POST", 6013, 56, 14, 1 }, { "FOUN", 6014, 57, 30, 1 } };
void rd_SetupInfo(void)
{
    sprnames[SPR_TRE2] = "PALM"; sprnames[SPR_SMIT] = "FERN"; sprnames[SPR_ELEC] = "NEST"; sprnames[SPR_COL1] = "BOAT";
    sprnames[SPR_CLIP] = "FILM"; sprnames[SPR_AMMO] = "FBOX"; sprnames[SPR_STIM] = "BATS"; sprnames[SPR_MEDI] = "BATL"; sprnames[SPR_SHOT] = "LENS"; sprnames[SPR_MGUN] = "MOTR";
    sprnames[SPR_ROCK] = "BULB"; sprnames[SPR_CELL] = "SHEE"; sprnames[SPR_PLAS] = "TELE"; sprnames[SPR_LAUN] = "FLSH"; sprnames[SPR_BFUG] = "VIEW";
    int o = S_VILE_STND;                                        // states of monsters that are not in this game
    for (int i = 0; i < sizeof props / sizeof *props; i++) for (int k = 0; k < NUMMOBJTYPES; k++) if (mobjinfo[k].doomednum == props[i].old) {
        int s = states[mobjinfo[k].spawnstate].sprite; sprnames[s] = props[i].lump; st(o, s, 0, -1, NULL, S_NULL); mobjinfo[k].spawnstate = o++; mobjinfo[k].doomednum = props[i].num; mobjinfo[k].radius = props[i].radius * FRACUNIT; mobjinfo[k].height = 16 * FRACUNIT; mobjinfo[k].flags = props[i].solid ? MF_SOLID : 0; break;
    }
    for (int d = 0; d < ND; d++) {
        int s = dinos[d].spr, k = dinos[d].kind, stand = o, run = o + 2, atk = o + 10, pain = o + 13, die = o + 15; o += 21; sprnames[s] = dinos[d].lump;
        int bright = FF_FULLBRIGHT, fly = k == PTERO;
        st(stand, s, 0, fly ? 6 : 10, (actionf_v)A_Look, stand + 1); st(stand + 1, s, 1, fly ? 6 : 10, (actionf_v)A_Look, stand);
        for (int i = 0; i < 8; i++) st(run + i, s, i / 2, kinds[k].tics, (actionf_v)A_Chase, run + (i + 1) % 8);
        st(atk, s, 4, 9, (actionf_v)A_FaceTarget, atk + 1); st(atk + 1, s, 5, 7, (actionf_v)A_RdBump, atk + 2); st(atk + 2, s, 4, 30, NULL, run);
        st(pain, s, 6, 3, NULL, pain + 1); st(pain + 1, s, 6, 3, NULL, run);
        st(die, s, 7 | bright, 5, (actionf_v)A_RdCaught, die + 1); st(die + 1, s, 8 | bright, 5, (actionf_v)A_Fall, die + 2); st(die + 2, s, 9 | bright, 9, NULL, die + 3);
        st(die + 3, s, 10 | bright, 12, NULL, die + 4); st(die + 4, s, 11 | bright, 7, NULL, die + 5); st(die + 5, s, 12 | bright, 6, NULL, S_NULL);
        mobjinfo_t *m = &mobjinfo[dinos[d].mt]; memset(m, 0, sizeof *m);
        m->doomednum = dinos[d].num; m->spawnstate = stand; m->seestate = run; m->meleestate = atk; m->painstate = pain; m->deathstate = m->xdeathstate = die; m->spawnhealth = kinds[k].hp; m->speed = kinds[k].speed; m->reactiontime = 8; m->painchance = 256; m->mass = 100;
        m->radius = kinds[k].radius * FRACUNIT; m->height = kinds[k].height * FRACUNIT; m->seesound = kinds[k].see; m->activesound = kinds[k].act; m->flags = MF_SOLID | MF_SHOOTABLE | MF_COUNTKILL | (fly ? MF_NOGRAVITY | MF_FLOAT : 0);
    }
    for (int i = 0; i < NUMMOBJTYPES; i++) {
        if (mobjinfo[i].doomednum == 47 || mobjinfo[i].doomednum == 30) mobjinfo[i].flags = 0;    // ferns and the boat: walk through
        if (mobjinfo[i].doomednum == 54) mobjinfo[i].radius = 14 * FRACUNIT;
        if (mobjinfo[i].doomednum == 48) mobjinfo[i].radius = 24 * FRACUNIT;
    }
    weaponinfo[wp_shotgun].ammo = weaponinfo[wp_plasma].ammo = am_clip; weaponinfo[wp_shotgun].flashstate = weaponinfo[wp_plasma].flashstate = S_NULL;
    st(S_PUNCH1, SPR_PUNG, 0, 1, NULL, S_PUNCH2); states[S_PUNCH2].action.acv = (actionf_v)A_RdPhone;
    states[S_PISTOL1].tics = 1; states[S_PISTOL2].action.acv = (actionf_v)A_RdCamera; states[S_PISTOL3].tics = 12;
    states[S_SGUN1].tics = 1; states[S_SGUN2].action.acv = (actionf_v)A_RdWide;
    states[S_CHAIN1].action.acv = states[S_CHAIN2].action.acv = (actionf_v)A_RdBurst;
    st(S_PLASMA1, SPR_PUNG, 0, 6, (actionf_v)A_RdTele, S_PLASMA2); st(S_PLASMA2, SPR_PUNG, 0, 24, (actionf_v)A_ReFire, S_PLASMA);
    st(S_MISSILE1, SPR_PUNG, 0, 1, NULL, S_MISSILE2); st(S_MISSILE2, SPR_PUNG, 0, 26, (actionf_v)A_RdFlashGun, S_MISSILE3);
    st(S_BFG1, SPR_PUNG, 0, 34, (actionf_v)A_RdViewOpen, S_BFG2); st(S_BFG2, SPR_PUNG, 0, 10, (actionf_v)A_RdView, S_BFG3); st(S_BFG3, SPR_PUNG, 0, 10, NULL, S_BFG4);
}

// ------------------------------------------------------------------ drawing
static void blit(patch_t *p, int x, int y, int bottom)
{
    int w = SHORT(p->width);
    for (int c = 0; c < w; c++) {
        int X = x + c; if (X < 0 || X >= 320) continue;
        column_t *col = (column_t *)((byte *)p + LONG(p->columnofs[c]));
        while (col->topdelta != 0xff) {
            byte *s = (byte *)col + 3; int Y = y + col->topdelta;
            for (int i = 0; i < col->length; i++, Y++) if (Y >= 0 && Y < bottom) I_VideoBuffer[Y * 320 + X] = s[i];
            col = (column_t *)((byte *)col + col->length + 4);
        }
    }
}
static void pic(const char *n, int x, int y) { blit(W_CacheLumpName((char *)n, PU_CACHE), x, y, 200); }
static void px(int x, int y, int c, int x0, int y0, int x1, int y1) { if (x >= x0 && x < x1 && y >= y0 && y < y1 && y < 168) I_VideoBuffer[y * 320 + x] = c; }
static void show_map(player_t *p);
void rd_DrawCamera(void)
{
    player_t *p = &players[consoleplayer]; pspdef_t *w = &p->psprites[ps_weapon];
    if (map_on && p->mo) { show_map(p); return; }
    if (!p->mo || p->playerstate != PST_LIVE || !w->state) return;
    static const struct { const char *lump; int lx, ly, lw, lh, cw, ch; } cam[RD_CAMERAS] = {
        { "CAMPHON", 35, 50, 90, 48, 120, 64 }, { "CAMWIDE", 50, 64, 70, 44, 264, 166 }, { "CAMNORM", 50, 64, 70, 44, 104, 65 }, { "CAMTELE", 50, 64, 70, 44, 104, 65 }, { "CAMBRST", 50, 64, 70, 44, 104, 65 }, { "CAMFLSO", 0, 0, 0, 0, 0, 0 }, { "CAMVIEW", 43, 46, 84, 54, 250, 161 } };
    int k = slot_of(p), busy = w->state == &states[S_CHAIN1] || w->state == &states[S_CHAIN2];
    int bx = (w->sx >> FRACBITS) - 1, by = (w->sy >> FRACBITS) - 32; if (by < 20) { bx /= 2; by /= 2; }
    if (in_focus) { bx = 0; if (by < 20) by = -4; }
    int kick = (k == 4 && w->state == &states[S_CHAIN2]) ? 2 : 0, ox = 75 + bx, oy = (k == 3 ? 58 : k == 5 ? 64 : k == 6 ? 62 : 61) + by + kick;
    memcpy(scene, I_VideoBuffer, sizeof scene);
    const char *lump = cam[k].lump; if (k == 2 && flash >= 3) lump = "CAMNFLS"; if (k == 4 && !busy) lump = "CAMBRSI"; if (k == 5 && flash > 0) lump = "CAMFLSH";
    if (k == 3 && zoom > 1.3) oy += (int)((zoom - 1.3) * 14);   // the long lens moves down while you look through it
    blit(W_CacheLumpName((char *)lump, PU_CACHE), ox, oy, 168);
    if (!cam[k].lw) return;
    int lw = cam[k].lw, lh = cam[k].lh, X0 = ox + cam[k].lx, Y0 = oy + cam[k].ly; double cw = cam[k].cw, ch = cam[k].ch;
    if (k == 3 && zoom < 3) { cw *= zoom / 3; ch *= zoom / 3; }
    if (in_focus && k != 1 && k != 6 && k != 3) { cw *= .8; ch *= .8; }
    double cx = 160, cy = k == 1 || k == 6 ? 84 : k == 3 ? 84 + 8 * zoom / 3 : 92, x0 = cx - cw / 2, y0 = cy - ch / 2; if (y0 + ch > 168) y0 = 168 - ch;
    int fresh = review <= 0;                                    // after a photo the screen holds the picture just taken
    for (int y = 0; y < lh; y++) for (int x = 0; x < lw; x++) {
        int sx = (int)(x0 + (x + .5) * cw / lw), sy = (int)(y0 + (y + .5) * ch / lh); if (sx < 0) sx = 0; if (sx > 319) sx = 319; if (sy < 0) sy = 0; if (sy > 167) sy = 167;
        if (fresh) shot[y * 90 + x] = scene[sy * 320 + sx];
        int o = k == 6 ? (lh - 1 - y) * 90 + (lw - 1 - x) : y * 90 + x;       // the view camera shows the world upside down
        int c = shot[o]; if (k == 6 && fresh && (x % 28 == 0 || y % 27 == 0)) c = 8;
        px(X0 + x, Y0 + y, c, 0, 0, 320, 168);
    }
    if (exposing) { int n = (int)(lw * (1 - (double)w->tics / 34)); for (int x = 0; x < n; x++) for (int y = 0; y < 3; y++) px(X0 + x, Y0 + lh - 4 + y, 1, 0, 0, 320, 168); return; }
    if (review > 0) { for (int x = 0; x < lw; x++) { px(X0 + x, Y0, 8, 0, 0, 320, 168); px(X0 + x, Y0 + lh - 1, 8, 0, 0, 320, 168); } for (int y = 0; y < lh; y++) { px(X0, Y0 + y, 8, 0, 0, 320, 168); px(X0 + lw - 1, Y0 + y, 8, 0, 0, 320, 168); } return; }
    // focus brackets follow the dinosaurs in the frame: orange = in reach, green = in focus
    int n = 0;
    EACH_MOBJ(th) {
        if (n >= 8) break; if (!is_dino(th)) continue;
        mobj_t *m = (mobj_t *)th; double d = dist_u(p->mo, m), a = diff_deg(p->mo, m);
        if (d > reach[k] || fabs(a) > (k == 1 ? 36 : k == 6 ? 44 : 12 / zoom + half_deg(m, d)) || !P_CheckSight(p->mo, m)) continue;
        double P = 160 * zoom, dep = d * cos(a / 57.29578), sc = P / (dep < 16 ? 16 : dep), mx = 160 - tan(a / 57.29578) * P, zz = (m->z - p->viewz) / 65536.0, h = kinds[KIND(m)].tall;
        double fy = 84 - zz * sc, ty = fy - h * sc, hw = (KIND(m) == LONGNECK ? 30 : 24) * sc;
        int L = X0 + (int)((mx - hw - x0) * lw / cw), R = X0 + (int)((mx + hw - x0) * lw / cw), U = Y0 + (int)((ty - y0) * lh / ch), B = Y0 + (int)((fy - y0) * lh / ch);
        if (k == 6) { int l = L, u = U; L = 2 * X0 + lw - 1 - R; R = 2 * X0 + lw - 1 - l; U = 2 * Y0 + lh - 1 - B; B = 2 * Y0 + lh - 1 - u; }
        if (R < X0 + 4 || L > X0 + lw - 4) continue;
        if (L < X0 + 1) L = X0 + 1; if (R > X0 + lw - 2) R = X0 + lw - 2; if (U < Y0 + 1) U = Y0 + 1; if (B > Y0 + lh - 2) B = Y0 + lh - 2; if (B > 166) B = 166; if (R - L < 5 || B - U < 5) continue;
        int c = m == locked && sharp() ? 2 : 1, s = (R - L) / 4; if (s < 2) s = 2; if (s > 6) s = 6; n++;
        for (int i = 0; i < s; i++) { px(L + i, U, c, X0, Y0, X0 + lw, Y0 + lh); px(R - i, U, c, X0, Y0, X0 + lw, Y0 + lh); px(L + i, B, c, X0, Y0, X0 + lw, Y0 + lh); px(R - i, B, c, X0, Y0, X0 + lw, Y0 + lh);
            px(L, U + i, c, X0, Y0, X0 + lw, Y0 + lh); px(R, U + i, c, X0, Y0, X0 + lw, Y0 + lh); px(L, B - i, c, X0, Y0, X0 + lw, Y0 + lh); px(R, B - i, c, X0, Y0, X0 + lw, Y0 + lh); }
    }
}
static int num(const char *f, int v, int x, int y, int adv, int digits)
{
    char b[12], n[12]; snprintf(b, sizeof b, digits == 2 ? "%02d" : "%d", v); for (char *c = b; *c; c++) { snprintf(n, sizeof n, f, *c - '0'); pic(n, x, y); x += adv; } return x;
}
// ------------------------------------------------------------------ the map: shows the places you have seen
#define MF_RDSEEN 0x40000000                                    // this dinosaur has been in view
static byte seen[4096], mapimg[320 * 168]; static double map_s, map_x, map_y;   // scale (pixels per unit) and the world point in the middle
#define MAPCX 160
#define MAPCY 84
int rd_MapOpen(void) { return map_on; }
void rd_ToggleMap(int o)
{
    player_t *p = &players[consoleplayer]; int want = o < 0 ? !map_on : o; if (want == map_on || !p->mo || p->playerstate != PST_LIVE || wontics) return;
    map_on = want; map_new = 1; in_shoot = 0; snd(RD_SND_PAPER, 7, 128);
}
void rd_SawPlace(int n)
{
    subsector_t *s = &subsectors[n]; vertex_t *v = segs[s->firstline].v1; mobj_t *me = players[consoleplayer].mo;
    if (!map_on && me && n < 4096 && hypot((v->x - me->x) / 65536.0, (v->y - me->y) / 65536.0) < 1000) seen[n] = 1;
}
static void look_around(player_t *p)
{
    if (!p->mo) return;
    int i = 0;
    EACH_MOBJ(th) {
        if (!is_dino(th)) continue;
        mobj_t *m = (mobj_t *)th; i++;
        if (KIND(m) == PTERO) {                                 // flies at head height, up and down a little
            fixed_t want = m->floorz + (fixed_t)((50 + 12 * sin((leveltime + i * 37) / 11.0)) * FRACUNIT), top = m->ceilingz - m->height - 4 * FRACUNIT; if (want > top) want = top;
            fixed_t d = want - m->z, v = 2 * FRACUNIT; m->z += d > v ? v : d < -v ? -v : d; m->momz = 0;
        }
        if (leveltime % 7 == 0 && !(m->flags & MF_RDSEEN) && dist_u(p->mo, m) < 900 && fabs(diff_deg(p->mo, m)) < 45 && P_CheckSight(p->mo, m)) m->flags |= MF_RDSEEN;
    }
}
extern int firstflat;
static int mx(fixed_t x) { return (int)floor(MAPCX + (x / 65536.0 - map_x) * map_s); }
static int my(fixed_t y) { return (int)floor(MAPCY - (y / 65536.0 - map_y) * map_s); }
static void dot(int x, int y, int c) { if (x >= 18 && x < 302 && y >= 21 && y < 148) mapimg[y * 320 + x] = c; }
static void stroke(int x0, int y0, int x1, int y1, int c, int fat)
{
    int n = abs(x1 - x0) > abs(y1 - y0) ? abs(x1 - x0) : abs(y1 - y0); if (!n) n = 1;
    for (int i = 0; i <= n; i++) { int x = x0 + (x1 - x0) * i / n, y = y0 + (y1 - y0) * i / n; dot(x, y, c); if (fat) { dot(x + 1, y, c); dot(x, y + 1, c); } }
}
static int place_seen(fixed_t x, fixed_t y) { int n = R_PointInSubsector(x, y) - subsectors; return n < 4096 && seen[n]; }
static void icon(const char *n, int x, int y) { patch_t *p = W_CacheLumpName((char *)n, PU_CACHE); blit(p, x - SHORT(p->width) / 2, y - SHORT(p->height) / 2, 168); }
static byte ink[8];                                             // map colours, looked up once in the palette
static byte nearest(int r, int g, int b) { byte *p = W_CacheLumpName((char *)levels[LV].pal, PU_CACHE); int best = 0, bd = 1 << 30; for (int i = 0; i < 256; i++) { int a = p[i * 3] - r, c = p[i * 3 + 1] - g, d = p[i * 3 + 2] - b, e = a * a + c * c + d * d; if (e < bd) { bd = e; best = i; } } return best; }
static int by_int(const void *a, const void *b) { return *(const int *)a - *(const int *)b; }
static void draw_paper_map(void)
{
    static const byte rgb[8][3] = { { 70, 46, 28 }, { 128, 164, 88 }, { 176, 132, 84 }, { 96, 168, 176 }, { 164, 154, 124 }, { 236, 214, 158 }, { 112, 82, 52 }, { 98, 138, 66 } };
    for (int i = 0; i < 8; i++) ink[i] = nearest(rgb[i][0], rgb[i][1], rgb[i][2]);
    blit(W_CacheLumpName("MAPPAPER", PU_CACHE), 0, 0, 168); { patch_t *t = W_CacheLumpName((char *)levels[LV].name, PU_CACHE); blit(t, 160 - SHORT(t->width) / 2, 9, 168); }
    double x0 = 1e9, x1 = -1e9, y0 = 1e9, y1 = -1e9;            // fit what has been seen
    for (int i = 0; i < numsubsectors; i++) if (seen[i]) for (int k = 0; k < subsectors[i].numlines; k++) { vertex_t *v = segs[subsectors[i].firstline + k].v1; double x = v->x / 65536.0, y = v->y / 65536.0; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y; }
    map_x = (x0 + x1) / 2; map_y = (y0 + y1) / 2; double w = x1 - x0 + 120, h = y1 - y0 + 120; if (w < 1500) w = 1500; if (h < 800) h = 800; map_s = 276 / w < 120 / h ? 276 / w : 120 / h;
    memcpy(mapimg, I_VideoBuffer, sizeof mapimg);
    static int cross[256]; static int flats[6]; static const char *names[6] = { "GRASS", "DIRT", "FWATER1", "SLABF", "SAND", "FWATER1" }; for (int i = 0; i < 6; i++) flats[i] = R_FlatNumForName((char *)names[i]);
    static byte tint[256]; static short tintflat[256]; int nt = 0;  // other levels: the average colour of each floor, a little towards paper
    byte *pal = W_CacheLumpName((char *)levels[LV].pal, PU_CACHE);
    for (int y = 21; y < 148; y++) {                            // the ground, row by row between the outer walls
        double wy = map_y - (y + .5 - MAPCY) / map_s; int n = 0;
        for (int i = 0; i < numlines && n < 256; i++) { line_t *l = &lines[i]; if (l->backsector) continue; double a = l->v1->y / 65536.0, b = l->v2->y / 65536.0; if ((a <= wy) == (b <= wy)) continue; double x = l->v1->x / 65536.0 + (wy - a) / (b - a) * (l->v2->x - l->v1->x) / 65536.0; cross[n++] = (int)floor(MAPCX + (x - map_x) * map_s + .5); }
        qsort(cross, n, sizeof *cross, by_int);
        for (int k = 0; k + 1 < n; k += 2) for (int x = cross[k]; x < cross[k + 1]; x++) {
            if (x < 18 || x >= 302) continue;
            subsector_t *s = R_PointInSubsector((fixed_t)((map_x + (x + .5 - MAPCX) / map_s) * 65536), (fixed_t)(wy * 65536)); int num = s - subsectors; if (num >= 4096 || !seen[num]) continue;
            int f = s->sector->floorpic, c = f == flats[1] ? ink[2] : f == flats[3] ? ink[4] : f == flats[4] ? ink[5] : f == flats[0] ? (s->sector->floorheight > 0 ? ink[7] : ink[1]) : ink[3];
            if (LV > 1) {
                int t = 0; while (t < nt && tintflat[t] != f) t++;
                if (t == nt && nt < 255) { byte *q = W_CacheLumpNum(firstflat + f, PU_CACHE); int r = 0, g = 0, b = 0; for (int i = 0; i < 4096; i += 4) { byte *z = pal + 3 * q[i]; r += z[0]; g += z[1]; b += z[2]; } tintflat[nt] = f; tint[nt++] = nearest(r / 1024 * 7 / 10 + 68, g / 1024 * 7 / 10 + 60, b / 1024 * 7 / 10 + 46); }
                mapimg[y * 320 + x] = tint[t]; continue;
            }
            if (c == ink[1] && (x * 7 + y * 13) % 29 == 0) c = ink[7];
            if (c == ink[3] && y % 4 == 0 && (x + y / 4 * 3) % 7 < 3) c = 8;
            mapimg[y * 320 + x] = c;
        }
    }
    for (int i = 0; i < numlines; i++) {
        line_t *l = &lines[i]; if (!(l->flags & ML_MAPPED)) continue;
        double dx = l->dx / 65536.0, dy = l->dy / 65536.0, len = hypot(dx, dy) + .01, cx = l->v1->x / 65536.0 + dx / 2, cy = l->v1->y / 65536.0 + dy / 2;   // only next to ground you have seen
        if (!place_seen((fixed_t)((cx + dy / len * 10) * 65536), (fixed_t)((cy - dx / len * 10) * 65536)) && (!l->backsector || !place_seen((fixed_t)((cx - dy / len * 10) * 65536), (fixed_t)((cy + dx / len * 10) * 65536)))) continue;
        int x = mx(l->v1->x), y = my(l->v1->y), X = mx(l->v2->x), Y = my(l->v2->y);
        if (!l->backsector) stroke(x, y, X, Y, ink[0], 1);
        else if (l->frontsector->floorheight != l->backsector->floorheight && l->frontsector->floorpic == l->backsector->floorpic) stroke(x, y, X, Y, ink[6], 0);
    }
    memcpy(I_VideoBuffer, mapimg, sizeof mapimg);
    for (thinker_t *th = thinkercap.next; th != &thinkercap; th = th->next) {
        if (th->function.acp1 != (actionf_p1)P_MobjThinker) continue;
        mobj_t *m = (mobj_t *)th; const char *n = NULL;
        if (is_dino(th)) { if (m->flags & MF_RDSEEN) n = kinds[KIND(m)].foot; }
        else if (place_seen(m->x, m->y)) { if (m->sprite == SPR_COL1) n = "MKBOAT"; else if (m->sprite == SPR_CLIP || m->sprite == SPR_AMMO || m->sprite == SPR_ROCK || m->sprite == SPR_CELL) n = "MKFILM"; else if (m->sprite == SPR_STIM || m->sprite == SPR_MEDI) n = "MKBATT"; else if (m->sprite == SPR_SHOT || m->sprite == SPR_MGUN || m->sprite == SPR_PLAS || m->sprite == SPR_LAUN || m->sprite == SPR_BFUG) n = "MKLENS"; }
        if (n) icon(n, mx(m->x), my(m->y));
    }
    for (int i = 0; i < caught_n; i++) icon("MKSLIDE", mx(caught_x[i]), my(caught_y[i]));
    for (int i = 0; i < numsectors; i++) if ((sectors[i].tag == 1 || sectors[i].tag == 2) && place_seen(sectors[i].soundorg.x, sectors[i].soundorg.y)) icon(gates & sectors[i].tag ? "MKGATEO" : sectors[i].tag == 1 ? "MKGATE1" : "MKGATE2", mx(sectors[i].soundorg.x), my(sectors[i].soundorg.y));
    if (LV > 1) for (int i = 0; i < numsectors; i++) if (sectors[i].tag == 3 && place_seen(sectors[i].soundorg.x, sectors[i].soundorg.y)) icon("MKEXIT", mx(sectors[i].soundorg.x), my(sectors[i].soundorg.y));
    memcpy(mapimg, I_VideoBuffer, sizeof mapimg);
}
static void show_map(player_t *p)
{
    if (map_new) { draw_paper_map(); map_new = 0; } else memcpy(I_VideoBuffer, mapimg, sizeof mapimg);
    double a = (double)p->mo->angle * M_PI / 2147483648.0, x = mx(p->mo->x), y = my(p->mo->y); int c = gametic / 9 & 1 ? 6 : 3;   // you: an arrow that blinks
    for (int j = -6; j <= 6; j++) for (int i = -6; i <= 6; i++) {
        double f = i * cos(a) - j * sin(a), s = fabs(i * sin(a) + j * cos(a)); int in = f > -4 && f < 5.5 && s < (5.5 - f) * .45, rim = f > -5 && f < 7 && s < (7 - f) * .5 + .3;
        int X = (int)x + i, Y = (int)y + j; if (rim && X > 0 && X < 320 && Y > 0 && Y < 168) I_VideoBuffer[Y * 320 + X] = in ? c : 7;
    }
}

// ------------------------------------------------------------------ gates, doors and the way out
static void say(char *s) { if (leveltime - saidtic < 70 && saidtic) return; saidtic = leveltime; players[consoleplayer].message = s; snd(RD_SND_EMPTY, 6, 128); }
static double to_sector(mobj_t *m, sector_t *s) { return hypot((s->soundorg.x - m->x) / 65536.0, (s->soundorg.y - m->y) / 65536.0); }
static void check_gates(player_t *p)
{
    static char text[64];
    if (!p->mo || p->playerstate != PST_LIVE || wontics) return;
    if (p->mo->subsector->sector->tag == 3) { wontics = 1; snd(RD_SND_WON, 8, 128); return; }
    for (int i = 0; i < numsectors; i++) {
        sector_t *s = &sectors[i]; int g = s->tag;
        if (g > 9) {                                            // these slide open for you, and for a dinosaur that follows you
            int near = to_sector(p->mo, s) < 130; if (!near && leveltime % 5 == 0) EACH_MOBJ(th) if (is_dino(th) && ((mobj_t *)th)->target && to_sector((mobj_t *)th, s) < 90) { near = 1; break; }
            if (!near) continue;
            vldoor_t *d = s->specialdata;
            if (d) { if (d->direction == -1) d->direction = 1; else if (d->direction == 0) d->topcountdown = 100; }
            else if (s->ceilingheight == s->floorheight) { line_t l; memset(&l, 0, sizeof l); l.tag = g; EV_DoDoor(&l, vld_blazeRaise); }
            continue;
        }
        if ((g != 1 && g != 2) || (gates & g) || to_sector(p->mo, s) > 170) continue;
        int left = (g == 1 ? levels[LV].first : levels[LV].need) - caught_n, lens = g == 1 && levels[LV].slot >= 0;
        if (lens ? !p->weaponowned[slots[levels[LV].slot]] : left > 0) {
            if (lens) say(levels[LV].want); else { snprintf(text, sizeof text, left == 1 ? "CATCH ONE MORE DINOSAUR." : "CATCH %d MORE DINOSAURS.", left); say(text); }
            continue;
        }
        line_t l; memset(&l, 0, sizeof l); l.tag = g; EV_DoDoor(&l, vld_open); gates |= g; p->message = g == 1 ? "THE GATE OPENS!" : "THE WAY OUT IS OPEN!";
    }
}

// ------------------------------------------------------------------ level start, bottom bar
static int pal_now = -1;
static void begin_level(void)                                   // first moment of a level: hand out the cameras
{
    player_t *p = &players[consoleplayer]; caught_n = photos = hits = wontics = bump_until = gates = saidtic = map_on = album_n = exposing = 0; locked = NULL; memset(seen, 0, sizeof seen);
    for (int i = 0; i < ND; i++) mobjinfo[dinos[i].mt].speed = kinds[dinos[i].kind].speed + (LV - 1);      // livelier in the later levels
    for (int i = 0; i < RD_CAMERAS; i++) p->weaponowned[slots[i]] = load.owned >> i & 1;
    p->ammo[am_clip] = load.film + (hard == 0 ? 6 : hard == 2 ? -2 : 0); p->ammo[am_misl] = load.bulbs; p->ammo[am_cell] = load.sheets;
}
void ST_Init(void) {}
void ST_Start(void)                                             // the level is loaded: its colours and its sky
{
    flash = review = 0; pal_now = -1; exposing = 0; locked = NULL; set_zoom(1);
    memcpy(colormaps, W_CacheLumpName((char *)levels[LV].map, PU_CACHE), 34 * 256); skytexture = R_TextureNumForName((char *)levels[LV].sky);
}
boolean ST_Responder(event_t *ev) { return false; }
void ST_Ticker(void)
{
    player_t *p = &players[consoleplayer];
    if (leveltime == 1) begin_level();
    if (flash > 0) flash--; if (review > 0) review--;
    if (map_on) return;
    if (p->readyweapon != wp_bfg || p->playerstate != PST_LIVE) exposing = 0;
    double want = p->readyweapon == wp_plasma && (in_focus || review > 8) && p->playerstate == PST_LIVE && !wontics ? 3 : 1; set_zoom(want > zoom ? (zoom + .34 > want ? want : zoom + .34) : (zoom - .5 < want ? want : zoom - .5));
    if (wontics) wontics++; else check_gates(p);
    look_around(p);
}
void ST_Drawer(boolean full, boolean refresh)
{
    player_t *p = &players[consoleplayer]; pic("STBAR", 0, 168); int a = weaponinfo[p->readyweapon].ammo; if (a != am_misl && a != am_cell) a = am_clip;
    num("BIGN%d", p->ammo[a] > 99 ? 99 : p->ammo[a], 12, 168, 14, 2); pic(a == am_misl ? "LBBULB" : a == am_cell ? "LBSHEE" : "LBFILM", a == am_clip ? 13 : 16, 187);
    int hp = p->health < 0 ? 0 : p->health > 100 ? 100 : p->health, w = (hp * 39 + 99) / 100, c = hp > 50 ? 4 : hp > 25 ? 5 : 6;
    for (int y = 186; y < 195; y++) for (int x = 0; x < w; x++) I_VideoBuffer[y * 320 + 70 + x] = c;
    for (int i = 0, s = caught_n > 6 ? caught_n - 6 : 0; s + i < caught_n && i < 6; i++) { char n[12]; snprintf(n, sizeof n, "THM%d", caught[s + i]); pic(n, 122 + i * 23, 175); }
    int x = num("SMLN%d", caught_n, 276, 186, 7, 1); pic("SMLSLA", x, 186); num("SMLN%d", totalkills, x + 7, 186, 7, 1);
    int pal = 0; if (p->damagecount) { pal = (p->damagecount + 5) >> 2; if (pal > 8) pal = 8; } else if (p->bonuscount) pal = 13;
    if (flash > 0) pal = 8 + (flash > 3 ? 3 : flash);
    if (map_on) pal = 0;
    if (pal != pal_now) { pal_now = pal; I_SetPalette((byte *)W_CacheLumpName((char *)levels[LV].pal, PU_CACHE) + pal * 768); }
}

// ------------------------------------------------------------------ app side
void rd_GetState(rd_state_t *s)
{
    player_t *p = &players[consoleplayer]; memset(s, 0, sizeof *s); if (gamestate != GS_LEVEL || !p->mo) return;
    s->caught = caught_n; s->total = totalkills; s->battery = p->health; s->film = p->ammo[am_clip]; s->seconds = leveltime / TICRATE; s->photos = photos; s->locked = sharp(); s->hits = hits; s->pictures = album_n; s->level = LV; s->need = levels[LV].need;
    int cur = p->pendingweapon != wp_nochange ? p->pendingweapon : p->readyweapon;
    for (int i = 0; i < RD_CAMERAS; i++) { if (p->weaponowned[slots[i]]) s->owned |= 1 << i; if (slots[i] == cur) s->camera = i; }
    s->map = map_on; s->state = p->playerstate != PST_LIVE ? 1 : wontics > 20 ? 2 : 0; s->x = p->mo->x >> 16; s->y = p->mo->y >> 16; s->angle = (int)DEG((double)(int)p->mo->angle);
}
void rd_SetDifficulty(int d) { hard = d < 0 ? 0 : d > 2 ? 2 : d; }
void rd_StartLevel(int n, int keep)
{
    player_t *p = &players[consoleplayer]; if (n < 1 || n > RD_LEVELS) n = 1;
    load.owned = kit[n]; load.film = 12; load.bulbs = n > 2 ? 4 : 0; load.sheets = 0;
    if (keep) { for (int i = 0; i < RD_CAMERAS; i++) if (p->weaponowned[slots[i]]) load.owned |= 1 << i; if (p->ammo[am_clip] > load.film) load.film = p->ammo[am_clip] > 40 ? 40 : p->ammo[am_clip]; if (p->ammo[am_misl] > load.bulbs) load.bulbs = p->ammo[am_misl]; load.sheets = p->ammo[am_cell]; }
    map_on = 0; G_DeferedInitNew(sk_medium, 1, n);
}
void rd_Test(int what)
{
    player_t *p = &players[consoleplayer]; if (!p->mo || p->playerstate != PST_LIVE) return;
    if (what == 2) { if (!wontics) { wontics = 1; snd(RD_SND_WON, 8, 128); } return; }
    for (int i = 0; i < RD_CAMERAS; i++) p->weaponowned[slots[i]] = 1;
    p->ammo[am_clip] = 50; p->ammo[am_misl] = 10; p->ammo[am_cell] = 5;
}
void rd_Restart(void) { map_on = 0; G_DeferedInitNew(sk_medium, 1, LV); }
void rd_Start(const char *wad)
{
    static char path[1024]; static char *argv[] = { "rawrdoom", "-iwad", path, "-warp", "1", "1", "-skill", "3", "-nogui", NULL }; static int started;
    if (started) return; started = 1; snprintf(path, sizeof path, "%s", wad); doomgeneric_Create(9, argv);
}
int rd_Frame(void) { doomgeneric_Tick(); return gametic; }
