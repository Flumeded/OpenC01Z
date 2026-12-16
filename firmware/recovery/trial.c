#include "tl_common.h"
#include "zb_api.h"
#include "bdb.h"
#include "trial.h"

static int state; /* 0 unknown, 1 trial, 2 confirmed */
static u32 seconds, joined_seconds, last_tick, last_scan;
enum { STARTING, COMMISSIONING, VERIFYING };
static unsigned phase;
extern void sampleLight_classicJoinStart(void);
static struct rec_slot own;

int trial_is_confirmed(void) {
    if (!state) {
        flash_read(C01Z_SLOT + REC_LIMIT, sizeof(own), (u8 *)&own);
        state = rec_usable(&own, C01Z_SLOT) && own.confirmed == REC_CONFIRMED ? 2 : 1;
        last_tick = clock_time();
    }
    return state == 2;
}

void trial_network_ready(int fresh) {
    if (trial_is_confirmed() || phase != STARTING) return;
    phase = fresh && own.generation == 2 ? COMMISSIONING : VERIFYING;
    seconds = 0;
    last_scan = last_tick = clock_time();
}

void trial_poll(void) {
    if (trial_is_confirmed()) return;
    int joined = zb_isDeviceJoinedNwk();
    if (phase == COMMISSIONING) {
        if (!joined) {
            if (zb_isDeviceFactoryNew() && BDB_STATE_GET() == BDB_STATE_IDLE &&
                clock_time_exceed(last_scan, 30000000)) {
                last_scan = clock_time();
                sampleLight_classicJoinStart();
            }
            return;
        }
        phase = VERIFYING;
        seconds = joined_seconds = 0;
        last_tick = clock_time();
    }
    if (!joined) joined_seconds = 0;
    if (clock_time_exceed(last_tick, 1000000)) {
        if (joined) ++joined_seconds;
        last_tick = clock_time();
        if (++seconds >= 240) SYSTEM_RESET();
    }
}

int trial_confirm(void) {
    if (trial_is_confirmed()) return 1;
    if (joined_seconds < 90 || !rec_usable(&own, C01Z_SLOT) || !zb_isDeviceJoinedNwk()) return 0;
    u32 mark = REC_CONFIRMED;
    flash_unlock();
    int ok = flash_writeWithCheck(C01Z_SLOT + REC_LIMIT + 20, 4, (u8 *)&mark);
    flash_lock();
    if (ok) state = 2;
    return ok;
}

int trial_arm(uint32_t size, uint32_t crc) {
    if (!trial_is_confirmed() || own.generation >= UINT32_MAX - 1) return 0;
    struct rec_slot peer = {REC_MAGIC, REC_PEER, own.generation + 1, size, crc, UINT32_MAX};
    struct rec_ticket t = {REC_PEER, peer.generation, crc, REC_ONCE};
    flash_erase(REC_PEER + REC_LIMIT);
    flash_erase(REC_TICKET);
    /* A partial descriptor or ticket cannot commit a trial. */
    struct rec_slot check;
    flash_read(REC_PEER + REC_LIMIT, sizeof(check), (u8 *)&check);
    struct rec_ticket before;
    flash_read(REC_TICKET, sizeof(before), (u8 *)&before);
    for (unsigned i=0; i<sizeof(check); ++i) if (((u8 *)&check)[i] != 0xff) return 0;
    for (unsigned i=0; i<sizeof(before); ++i) if (((u8 *)&before)[i] != 0xff) return 0;
    return flash_writeWithCheck(REC_PEER + REC_LIMIT, sizeof(peer), (u8 *)&peer) &&
           flash_writeWithCheck(REC_TICKET, 12, (u8 *)&t) &&
           flash_writeWithCheck(REC_TICKET + 12, 4, (u8 *)&t.once);
}
