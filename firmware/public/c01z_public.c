#include "tl_common.h"
#include "zcl_include.h"
#include "c01z_public.h"

#ifdef C01Z_DIRECT_LQI
#include "c01z_service.h"
#endif
enum { LIGHT_SETTINGS_ITEM = 0x90 };
u8 c01z_floor = 4;
u16 c01z_pwm_hz = 500;

#ifdef C01Z_PARENT_POLICY
#include "zb_api.h"
#include "bdb.h"
#include "zb_common.h"

enum { PARENT_POLICY_ITEM = 0x91 };
u8 c01z_coordinator_only;
void sampleLight_rejoinTimerStart(void);

u8 __real_tl_zbAdditionNeighborTableUpdate(tl_zb_addition_neighbor_entry_t *entry);

#ifdef C01Z_LINK_RECOVERY
#include "c01z_link.h"
enum { PARENT_TRIAL_MS = 180000, VERIFIED_STRICT = 0xa5 };
static bool trial_active;
static u32 policy_now, trial_start;
#endif

#ifdef C01Z_PARENT_TRACE
c01z_parent_trace_t c01z_parent_trace = {.length = sizeof(c01z_parent_trace_t) - 1};

static void count_event(u8 *count)
{
    if (*count < 255) ++*count;
}

#ifdef C01Z_DIRECT_LQI
/* The vendor parent chooser reads this SDK variable directly. Only relax it
 * for a real coordinator candidate in a restricted scan; restore the saved
 * value on the rejoin confirmation and every exit from the policy. */
static bool lqi_changed;
static u8 previous_lqi;

static void restore_parent_lqi(void)
{
    if (lqi_changed) NWK_NEIGHBORTBL_ADD_LQITHRESHOLD = previous_lqi;
    lqi_changed = FALSE;
}

static void consider_direct_lqi(u8 lqi)
{
    if (!lqi || lqi >= NWK_NEIGHBORTBL_ADD_LQITHRESHOLD) return;
    if (!lqi_changed) previous_lqi = NWK_NEIGHBORTBL_ADD_LQITHRESHOLD;
    lqi_changed = TRUE;
    NWK_NEIGHBORTBL_ADD_LQITHRESHOLD = lqi;
}
#endif

static void begin_trace(void)
{
    c01z_parent_trace = (c01z_parent_trace_t){.length = sizeof(c01z_parent_trace_t) - 1, .outcome = 1};
}

void c01z_trace_rejoin_request(u8 status)
{
    if (!trial_active) return;
    count_event(&c01z_parent_trace.rejoin_requests);
    c01z_parent_trace.request_status = status;
}

void c01z_trace_rejoin_confirm(u8 status)
{
#ifdef C01Z_DIRECT_LQI
    restore_parent_lqi();
#endif
    if (!trial_active) return;
    count_event(&c01z_parent_trace.confirmations);
    c01z_parent_trace.confirm_status = status;
}
#endif

static bool restrict_parents(void)
{
#ifdef C01Z_LINK_RECOVERY
    if (trial_active) return TRUE;
#endif
    return c01z_coordinator_only;
}

/* The pinned ED stack admits beacon sources here before it chooses a parent. */
u8 __wrap_tl_zbAdditionNeighborTableUpdate(tl_zb_addition_neighbor_entry_t *entry)
{
    if (restrict_parents() &&
        (entry->addrMode != ZB_ADDR_16BIT_DEV_OR_BROADCAST || entry->shortAddr != 0))
    {
#ifdef C01Z_PARENT_TRACE
        if (trial_active)
            count_event(entry->addrMode == ZB_ADDR_16BIT_DEV_OR_BROADCAST ?
                        &c01z_parent_trace.rejected_short : &c01z_parent_trace.rejected_other);
#endif
        return NWK_STATUS_INVALID_REQUEST;
    }
#ifdef C01Z_PARENT_TRACE
    if (trial_active) {
        count_event(&c01z_parent_trace.coordinator_beacons);
#ifdef C01Z_DIRECT_LQI
        if (c01z_parent_trace.coordinator_beacons == 1 || entry->lqi < c01z_parent_trace.minimum_lqi)
            c01z_parent_trace.minimum_lqi = entry->lqi;
        if (entry->lqi > c01z_parent_trace.maximum_lqi) c01z_parent_trace.maximum_lqi = entry->lqi;
        if (entry->lqi < (lqi_changed ? previous_lqi : NWK_NEIGHBORTBL_ADD_LQITHRESHOLD))
            count_event(&c01z_parent_trace.below_threshold);
#endif
        c01z_parent_trace.last_lqi = entry->lqi;
        c01z_parent_trace.last_flags = entry->potentialParent | (entry->edCapacity << 1) | (entry->permitJoining << 2);
        u8 status = __real_tl_zbAdditionNeighborTableUpdate(entry);
        c01z_parent_trace.last_insert_status = status;
#ifdef C01Z_DIRECT_LQI
        if (status == 0) consider_direct_lqi(entry->lqi);
#endif
        return status;
    }
#endif
#ifdef C01Z_DIRECT_LQI
    if (c01z_coordinator_only) {
        u8 status = __real_tl_zbAdditionNeighborTableUpdate(entry);
        if (status == 0) consider_direct_lqi(entry->lqi);
        return status;
    }
#endif
    return __real_tl_zbAdditionNeighborTableUpdate(entry);
}

bool c01z_parent_mismatch(void)
{
    return restrict_parents() && zb_isDeviceJoinedNwk() && zb_getParentShortAddr() != 0;
}

static u8 save_parent_policy(u8 value)
{
    u8 check, record = value;
#ifdef C01Z_LINK_RECOVERY
    if (value) record = VERIFIED_STRICT;
#endif
    if (nv_flashWriteNew(1, NV_MODULE_APP, PARENT_POLICY_ITEM, 1, &record) != NV_SUCC ||
        nv_flashReadNew(1, NV_MODULE_APP, PARENT_POLICY_ITEM, 1, &check) != NV_SUCC ||
        check != record) return ZCL_STA_FAILURE;
    c01z_coordinator_only = value;
    return ZCL_STA_SUCCESS;
}

#ifdef C01Z_LINK_RECOVERY
static void end_parent_trial(bool expired)
{
#ifdef C01Z_DIRECT_LQI
    restore_parent_lqi();
#endif
#ifdef C01Z_PARENT_TRACE
    c01z_parent_trace.outcome = expired ? 2 : 3;
#else
    (void)expired;
#endif
    trial_active = FALSE;
    tl_zbAdditionNeighborReset();
    if (!zb_isDeviceFactoryNew() && !zb_isDeviceJoinedNwk())
        sampleLight_rejoinTimerStart();
}

void c01z_parent_trial_poll(u32 now)
{
    policy_now = now;
    if (trial_active && now - trial_start >= PARENT_TRIAL_MS)
        end_parent_trial(TRUE);
}

bool c01z_parent_trial_direct(void)
{
    return trial_active && zb_isDeviceJoinedNwk() && zb_getParentShortAddr() == 0;
}

void c01z_parent_trial_confirm(void)
{
    if (!c01z_parent_trial_direct()) return;
    if (save_parent_policy(1) == ZCL_STA_SUCCESS) {
#ifdef C01Z_DIRECT_LQI
        restore_parent_lqi();
#endif
#ifdef C01Z_PARENT_TRACE
        c01z_parent_trace.outcome = 4;
#endif
        trial_active = FALSE;
    }
}
#endif

static u8 set_parent_policy(const u8 *data, u16 length)
{
    if (!data || length != 1) return ZCL_STA_MALFORMED_COMMAND;
    u8 value = *data;
    if (value > 1) return ZCL_STA_INVALID_VALUE;
#ifdef C01Z_LINK_RECOVERY
    if (trial_active) {
        if (!value) end_parent_trial(FALSE);
        return ZCL_STA_SUCCESS;
    }
#endif
    if (value == c01z_coordinator_only) return ZCL_STA_SUCCESS;
    if (BDB_STATE_GET() != BDB_STATE_IDLE) return ZCL_STA_FAILURE;
#ifdef C01Z_LINK_RECOVERY
    if (value) {
        trial_active = TRUE;
        trial_start = policy_now;
#ifdef C01Z_PARENT_TRACE
        begin_trace();
#endif
        c01z_link_begin_parent_trial();
    } else
#endif
    if (save_parent_policy(value) != ZCL_STA_SUCCESS) return ZCL_STA_FAILURE;
#ifdef C01Z_DIRECT_LQI
    if (!value) restore_parent_lqi();
#endif
    if (value) {
        tl_zbAdditionNeighborReset();
        if (c01z_parent_mismatch()) sampleLight_rejoinTimerStart();
    }
    return ZCL_STA_SUCCESS;
}
#endif

/* Store a versioned record with explicit byte order. */
static int valid(u8 floor, u16 hz)
{
    return floor >= 1 && floor <= 100 && (hz == 500 || hz == 1000 || hz == 2000);
}

void c01z_light_settings_load(void)
{
#ifdef C01Z_DIRECT_LQI
    c01z_service_load();
#endif
#ifdef C01Z_PARENT_POLICY
    u8 policy = 0;
    if (nv_flashReadNew(1, NV_MODULE_APP, PARENT_POLICY_ITEM, 1, &policy) != NV_SUCC)
        policy = 0;
#ifdef C01Z_LINK_RECOVERY
    c01z_coordinator_only = policy == VERIFIED_STRICT;
    trial_active = FALSE;
    /* Old builds saved 1 before joining. Give that request one trial, with
     * automatic selection recoverable even if power is lost during migration. */
    if (policy == 1 && save_parent_policy(0) == ZCL_STA_SUCCESS) {
        trial_start = policy_now;
        trial_active = TRUE;
#ifdef C01Z_PARENT_TRACE
        begin_trace();
#endif
        c01z_link_begin_parent_trial();
    }
#else
    c01z_coordinator_only = policy == 1;
#endif
#endif
    u8 rec[4];
    if (nv_flashReadNew(1, NV_MODULE_APP, LIGHT_SETTINGS_ITEM, sizeof(rec), rec) != NV_SUCC)
        return;
    u16 hz = rec[2] | ((u16)rec[3] << 8);
    if (rec[0] == 1 && valid(rec[1], hz)) {
        c01z_floor = rec[1];
        c01z_pwm_hz = hz;
    }
}

u8 c01z_light_setting_write(u8 command, const u8 *data, u16 length)
{
#ifdef C01Z_PARENT_POLICY
#ifdef C01Z_DIRECT_LQI
    if (command == 6) return c01z_countdown_set(data, length);
    if (command == 5) return c01z_daily_set(data, length);
#endif
    if (command == 4) return set_parent_policy(data, length);
#endif
    u8 floor = c01z_floor;
    u16 hz = c01z_pwm_hz;
    if (command != 2 && command != 3) return ZCL_STA_UNSUP_CLUSTER_COMMAND;
    if (!data || length != (command == 2 ? 1 : 2)) return ZCL_STA_MALFORMED_COMMAND;
    if (command == 2) floor = data[0];
    else hz = data[0] | ((u16)data[1] << 8);
    if (!valid(floor, hz)) return ZCL_STA_INVALID_VALUE;
    if (floor == c01z_floor && hz == c01z_pwm_hz) return ZCL_STA_SUCCESS;
    u8 rec[4] = {1, floor, hz & 255, hz >> 8}, check[4];
    if (nv_flashWriteNew(1, NV_MODULE_APP, LIGHT_SETTINGS_ITEM, 4, rec) != NV_SUCC ||
        nv_flashReadNew(1, NV_MODULE_APP, LIGHT_SETTINGS_ITEM, 4, check) != NV_SUCC ||
        memcmp(check, rec, 4)) return ZCL_STA_FAILURE;
    c01z_floor = floor;
    c01z_pwm_hz = hz;
    c01z_refresh_level();
    return ZCL_STA_SUCCESS;
}

u16 c01z_light_compare(u8 level, u16 period)
{
    if (!level) return 0;
    if (level >= 254) return period;
    u32 floor = ((u32)period * c01z_floor + 500) / 1000;
    u32 x = level - 1;
    /* A small linear component keeps the first steps distinct at 2 kHz. */
    return floor + ((period - floor) * x * (x + 32) / (253u * 285u));
}
