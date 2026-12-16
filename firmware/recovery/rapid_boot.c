#include "tl_common.h"
#ifndef C01Z_PUBLIC
#include "trial.h"
#endif
#include "rapid_boot.h"
#include "c01z_diag.h"

static u32 started, clear_tick, clear_delay_us;
static u8 light_held;

static int save_count(u8 value)
{
    u8 check;
    return nv_flashWriteNew(1, NV_MODULE_APP, NV_ITEM_APP_POWER_CNT, 1, &value) == NV_SUCC &&
           nv_flashReadNew(1, NV_MODULE_APP, NV_ITEM_APP_POWER_CNT, 1, &check) == NV_SUCC &&
           check == value;
}

/* Called on cold application entry, before stack_init restores the network.
 * The SDK reset marker survives loss of power during the local NV reset. */
void rapid_boot_init(void)
{
    u8 previous = 0;
    started = clock_time();
    clear_tick = started;
    clear_delay_us = 0;
    light_held = 1;
#ifdef C01Z_PUBLIC
    /* B85 PM leaves this application byte intact on pin, software and watchdog
     * resets. Only a power cycle starts it at zero. Resume a marked erase
     * even if power stayed on, but never count an ambiguous warm restart. */
    u8 retained = analog_read(DEEP_ANA_REG1);
    analog_write(DEEP_ANA_REG1, 0xad);
    if (!nv_facrotyNewRstFlagCheck() &&
        (retained != 0 || analog_read(DEEP_ANA_REG1) != 0xad)) {
        u8 count;
        if (nv_flashReadNew(1, NV_MODULE_APP, NV_ITEM_APP_POWER_CNT, 1, &count) == NV_SUCC && count)
            (void)save_count(0);
        c01z_diag_boot(4);
        return;
    }
#else
    if (!trial_is_confirmed())
        return;
#endif

    if (!nv_facrotyNewRstFlagCheck()) {
        nv_sts_t status = nv_flashReadNew(1, NV_MODULE_APP, NV_ITEM_APP_POWER_CNT, 1, &previous);
        if (status == NV_ITEM_NOT_FOUND)
            previous = 0;
        else if (status != NV_SUCC) {
            c01z_diag_boot(0xff);
            return;
        }
        if (previous != 2) {
            u8 count = previous == 1 ? 2 : 1;
            clear_delay_us = 5000000;
            c01z_diag_boot(save_count(count) ? count : 0xff);
            return;
        }
        nv_facrotyNewRstFlagSet();
        if (!nv_facrotyNewRstFlagCheck()) {
            clear_delay_us = 5000000;
            c01z_diag_boot(0xff);
            return;
        }
    }
    /* Only development NV is reset. The SDK preserves the NWK frame counter.
     * On this same boot BDB sees a fresh device and starts network steering. */
    nv_resetToFactoryNew();
    c01z_diag_boot(3);
}

int rapid_boot_light_held(void)
{
    return light_held;
}

void rapid_boot_poll(void)
{
    if (light_held && clock_time_exceed(started, 2000000)) {
        light_held = 0;
        light_restore_after_boot();
    }
    if (clear_delay_us && clock_time_exceed(clear_tick, clear_delay_us)) {
        if (save_count(0)) {
            clear_delay_us = 0;
            c01z_diag_boot(0);
        } else {
            clear_tick = clock_time();
            clear_delay_us = 1000000;
        }
    }
}
