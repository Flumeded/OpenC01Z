/* Run the patched commissioning callbacks with a deterministic timer and radio. */
#include "tl_common.h"
#include "zb_api.h"
#include "bdb.h"
#include "zcl_include.h"
#include "ota.h"

static int joined, fresh, busy, attempts, recorded, ota_queries, schedules;
static s32 delay_ms;
static int security_mode = -1;
static ev_timer_event_t timer;
static ev_timer_event_t *schedule(s32 delay)
{
    ++schedules;
    delay_ms = delay;
    return &timer;
}
#undef BDB_STATE_GET
#define BDB_STATE_GET() (busy ? -1 : BDB_STATE_IDLE)
#undef TL_ZB_TIMER_SCHEDULE
#define TL_ZB_TIMER_SCHEDULE(cb, data, ms) schedule(ms)
#undef TL_ZB_TIMER_CANCEL
#define TL_ZB_TIMER_CANCEL(handle) (*(handle) = NULL)
#define zb_isDeviceJoinedNwk() joined
#define zb_isDeviceFactoryNew() fresh
#undef zb_random
#define zb_random() 23
#define zb_rejoinSecModeSet(mode) (security_mode = (mode))
#define zb_rejoinReq(mask, duration) (++attempts, 0)
#define ota_queryStart(interval) (++ota_queries)
#undef printf
#define printf(...) ((void)0)
#define tl_zbMacChannelSet(channel) ((void)(channel))
#ifdef C01Z_PARENT_POLICY
#include "zb_common.h"
static u16 parent;
static int writes, clears, insertions, fail_write;
static u8 stored = 0xff;
#define zb_getParentShortAddr() parent
#define tl_zbAdditionNeighborReset() (++clears)
#ifdef C01Z_DIRECT_LQI
u8 NWK_NEIGHBORTBL_ADD_LQITHRESHOLD = 69;
void c01z_service_reply(bool repaired) {}
void c01z_service_load(void) {}
u8 c01z_countdown_set(const u8 *data, u16 length) { return ZCL_STA_INVALID_VALUE; }
u8 c01z_daily_set(const u8 *data, u16 length) { return ZCL_STA_INVALID_VALUE; }
#endif
#include "c01z_public.c"
void c01z_refresh_level(void) {}
u8 __real_tl_zbAdditionNeighborTableUpdate(tl_zb_addition_neighbor_entry_t *entry)
{
    ++insertions;
#ifdef C01Z_DIRECT_LQI
    if (entry->lqi) return 0;
#endif
    return 42;
}
nv_sts_t nv_flashWriteNew(u8 single, u16 module, u8 item, u16 len, u8 *value)
{
    if (fail_write || module != NV_MODULE_APP || item != PARENT_POLICY_ITEM || len != 1)
        return NV_ITEM_NOT_FOUND;
    ++writes;
    stored = *value;
    return NV_SUCC;
}
nv_sts_t nv_flashReadNew(u8 single, u8 module, u8 item, u16 len, u8 *value)
{
    if (module != NV_MODULE_APP || item != PARENT_POLICY_ITEM || len != 1 || stored == 0xff)
        return NV_ITEM_NOT_FOUND;
    *value = stored;
    return NV_SUCC;
}
#endif
#ifdef C01Z_LINK_RECOVERY
#include "c01z_link.h"
static int submissions, routes, rejected, events[LINK_VERIFIED+1];
static u8 last_seq;
u8 zcl_attr_imageUpgradeStatus;
#define zdo_ifZdoNwkManagerIdle() (!busy)
zdo_status_t zb_zdoNodeDescReq(u16 dst, zdo_node_descriptor_req_t *req, u8 *sn, zdo_callback cb)
{
    if (dst || req->nwk_addr_interest || cb || rejected) return ZDO_NOT_SUPPORTED;
    ++submissions;
    *sn = ++last_seq;
    return ZDO_SUCCESS;
}
u8 zb_routeDiscReq(nlme_routeDisc_req_t *route)
{
    if (route->dstAddrMode != ZB_ADDR_16BIT_DEV_OR_BROADCAST || route->dstAddr) return 1;
    ++routes;
    return 0;
}
void c01z_diag_link(u8 event, u8 detail, u8 sequence) { ++events[event]; }
#include "c01z_link.c"
#endif
#include "zb_appCb.c"

void c01z_diag_commissioning(u8 status) { recorded = status; }
#define CHECK(c) do { if (!(c)) return __LINE__; } while (0)
#ifdef C01Z_LINK_RECOVERY
#include "link_test.h"
#endif
int main(void)
{
    joined = 1; /* parent-loss may precede clearing the joined flag */
    zbdemo_bdbCommissioningCb(BDB_COMMISSION_STA_PARENT_LOST, NULL);
    CHECK(recorded == BDB_COMMISSION_STA_PARENT_LOST && schedules == 1 && delay_ms == 3023);
    zbdemo_bdbCommissioningCb(BDB_COMMISSION_STA_REJOIN_FAILURE, NULL);
    CHECK(schedules == 1);
    busy = 1;
    CHECK(sampleLight_rejoinBackoff(NULL) == 1000 && !attempts);
    busy = 0;
    CHECK(sampleLight_rejoinBackoff(NULL) == 6023 && attempts == 1 && security_mode == REJOIN_SECURITY);
    for (int i = 0; i < 5; ++i) sampleLight_rejoinBackoff(NULL);
    CHECK(sampleLight_rejoinBackoff(NULL) == 60023);
    zbdemo_bdbCommissioningCb(BDB_COMMISSION_STA_SUCCESS, NULL);
    CHECK(!rejoinBackoffTimerEvt && !parentLost && ota_queries == 1);
    joined = 0;
    zbdemo_bdbCommissioningCb(BDB_LOSS_CONNECTIVITY, NULL);
    CHECK(schedules == 2 && delay_ms == 3023);
    fresh = 1;
    CHECK(sampleLight_rejoinBackoff(NULL) < 0 && !rejoinBackoffTimerEvt);
#ifdef C01Z_PARENT_POLICY
    fresh = 0;
    joined = 1;
    parent = 0x1234;
    u8 on = 1, off = 0, invalid = 2;
    tl_zb_addition_neighbor_entry_t beacon = {.addrMode = ZB_ADDR_16BIT_DEV_OR_BROADCAST, .shortAddr = parent};
    c01z_light_settings_load();
    CHECK(!c01z_coordinator_only && !c01z_parent_mismatch());
    CHECK(__wrap_tl_zbAdditionNeighborTableUpdate(&beacon) == 42);
    CHECK(c01z_light_setting_write(4, &on, 0) == ZCL_STA_MALFORMED_COMMAND);
    CHECK(c01z_light_setting_write(4, &invalid, 1) == ZCL_STA_INVALID_VALUE);
#ifndef C01Z_LINK_RECOVERY
    fail_write = 1;
    CHECK(c01z_light_setting_write(4, &on, 1) == ZCL_STA_FAILURE);
    fail_write = 0;
#endif
    busy = 1;
    CHECK(c01z_light_setting_write(4, &on, 1) == ZCL_STA_FAILURE);
    busy = 0;
    CHECK(!writes && !clears && !rejoinBackoffTimerEvt);
    CHECK(c01z_light_setting_write(4, &on, 1) == ZCL_STA_SUCCESS);
    CHECK(c01z_parent_mismatch() && clears == 1 && rejoinBackoffTimerEvt && delay_ms == 3023);
    CHECK(c01z_light_setting_write(4, &on, 1) == ZCL_STA_SUCCESS && clears == 1);
#ifdef C01Z_LINK_RECOVERY
    CHECK(trial_active && !writes && !c01z_coordinator_only);
#else
    CHECK(writes == 1);
#endif
    CHECK(__wrap_tl_zbAdditionNeighborTableUpdate(&beacon) == NWK_STATUS_INVALID_REQUEST);
    beacon.shortAddr = 0;
    beacon.addrMode = ZB_ADDR_64BIT_DEV;
    CHECK(__wrap_tl_zbAdditionNeighborTableUpdate(&beacon) == NWK_STATUS_INVALID_REQUEST);
    beacon.addrMode = ZB_ADDR_16BIT_DEV_OR_BROADCAST;
    CHECK(__wrap_tl_zbAdditionNeighborTableUpdate(&beacon) == 42 && insertions == 2);
#ifdef C01Z_PARENT_TRACE
    CHECK(c01z_parent_trace.coordinator_beacons == 1 && c01z_parent_trace.last_insert_status == 42);
    CHECK(c01z_parent_trace.rejected_short == 1 && c01z_parent_trace.rejected_other == 1);
#ifdef C01Z_DIRECT_LQI
    CHECK(c01z_parent_trace.length == 15 && NWK_NEIGHBORTBL_ADD_LQITHRESHOLD == 69);
    beacon.lqi = 48;
    CHECK(__wrap_tl_zbAdditionNeighborTableUpdate(&beacon) == 0 && NWK_NEIGHBORTBL_ADD_LQITHRESHOLD == 48);
    beacon.lqi = 43;
    CHECK(__wrap_tl_zbAdditionNeighborTableUpdate(&beacon) == 0 && NWK_NEIGHBORTBL_ADD_LQITHRESHOLD == 43);
    CHECK(c01z_parent_trace.minimum_lqi == 0 && c01z_parent_trace.maximum_lqi == 48);
    CHECK(c01z_parent_trace.below_threshold == 3);
    beacon.lqi = 0;
#else
    CHECK(c01z_parent_trace.length == 12);
#endif
#endif
    int before = attempts;
    CHECK(sampleLight_rejoinBackoff(NULL) > 0 && attempts == before + 1);
#ifdef C01Z_PARENT_TRACE
    CHECK(c01z_parent_trace.rejoin_requests == 1 && !c01z_parent_trace.request_status);
    c01z_trace_rejoin_confirm(0xc3);
#ifdef C01Z_DIRECT_LQI
    CHECK(NWK_NEIGHBORTBL_ADD_LQITHRESHOLD == 69);
#endif
    CHECK(c01z_parent_trace.confirmations == 1 && c01z_parent_trace.confirm_status == 0xc3);
#endif
    parent = 0;
    zbdemo_bdbCommissioningCb(BDB_COMMISSION_STA_SUCCESS, NULL);
    CHECK(!c01z_parent_mismatch() && !rejoinBackoffTimerEvt);
#ifdef C01Z_LINK_RECOVERY
    /* A direct join without a reply, or a reply to an earlier transaction,
     * must never commit an unproven parent. */
    CHECK(!writes && trial_active);
    c01z_link_poll(1000);
    CHECK(waiting && probed_direct);
    zdo_node_descript_resp_t desc = {.seq_num = seq};
    zdo_zdpDataInd_t rsp = {.clusterId = NODE_DESC_RSP_CLID, .seq_num = seq,
                            .zpdu = (u8 *)&desc, .length = sizeof(desc)};
    rsp.seq_num++;
    c01z_link_response(&rsp);
    CHECK(!writes && trial_active);
    rsp.seq_num = seq;
    fail_write = 1;
    c01z_link_response(&rsp);
    CHECK(!writes && trial_active);
    fail_write = 0;
    c01z_link_poll(17000);
    desc.seq_num = rsp.seq_num = seq;
    c01z_link_response(&rsp);
    CHECK(writes == 1 && stored == VERIFIED_STRICT && !trial_active && c01z_coordinator_only);
#endif
    c01z_coordinator_only = 0;
    c01z_light_settings_load();
    CHECK(c01z_coordinator_only == 1);
    parent = 0x1234;
    zbdemo_bdbInitCb(BDB_INIT_STATUS_SUCCESS, 1);
    CHECK(rejoinBackoffTimerEvt);
    CHECK(c01z_light_setting_write(4, &off, 1) == ZCL_STA_SUCCESS);
    CHECK(sampleLight_rejoinBackoff(NULL) < 0);
    beacon.shortAddr = parent;
    CHECK(__wrap_tl_zbAdditionNeighborTableUpdate(&beacon) == 42);
    c01z_light_settings_load();
    CHECK(!c01z_coordinator_only && !c01z_parent_mismatch());
#ifdef C01Z_LINK_RECOVERY
    /* No coordinator reply: duplicates cannot extend the trial. A reset
     * during it finds automatic parenting in NV. Timer math spans wrap. */
#ifdef C01Z_DIRECT_LQI
    beacon.shortAddr = 0;
    beacon.lqi = 36;
    CHECK(__wrap_tl_zbAdditionNeighborTableUpdate(&beacon) == 0);
    CHECK(NWK_NEIGHBORTBL_ADD_LQITHRESHOLD == 69);
#endif
    u32 start = 0xffff1000u;
    c01z_link_poll(start);
    CHECK(c01z_light_setting_write(4, &on, 1) == ZCL_STA_SUCCESS);
    CHECK(stored == 0 && trial_active);
#ifdef C01Z_DIRECT_LQI
    beacon.shortAddr = parent;
    CHECK(__wrap_tl_zbAdditionNeighborTableUpdate(&beacon) == NWK_STATUS_INVALID_REQUEST);
    CHECK(NWK_NEIGHBORTBL_ADD_LQITHRESHOLD == 69);
    beacon.shortAddr = 0;
    CHECK(__wrap_tl_zbAdditionNeighborTableUpdate(&beacon) == 0);
    CHECK(NWK_NEIGHBORTBL_ADD_LQITHRESHOLD == 36);
    beacon.lqi = 0;
#endif
    c01z_link_poll(start + PARENT_TRIAL_MS - 100);
    CHECK(c01z_light_setting_write(4, &on, 1) == ZCL_STA_SUCCESS);
    joined = 0;
    c01z_link_poll(start + PARENT_TRIAL_MS);
    CHECK(!trial_active && stored == 0 && rejoinBackoffTimerEvt);
#ifdef C01Z_PARENT_TRACE
#ifdef C01Z_DIRECT_LQI
    CHECK(NWK_NEIGHBORTBL_ADD_LQITHRESHOLD == 69);
#endif
    CHECK(c01z_parent_trace.outcome == 2 && !c01z_parent_trace.confirmations);
    c01z_trace_rejoin_confirm(0);
    CHECK(!c01z_parent_trace.confirmations);
#endif
    CHECK(__wrap_tl_zbAdditionNeighborTableUpdate(&beacon) == 42);
    joined = 1;
    zbdemo_bdbCommissioningCb(BDB_COMMISSION_STA_SUCCESS, NULL);
    CHECK(c01z_light_setting_write(4, &on, 1) == ZCL_STA_SUCCESS);
    CHECK(c01z_light_setting_write(4, &off, 1) == ZCL_STA_SUCCESS);
    CHECK(!trial_active && !c01z_coordinator_only && stored == 0);
    CHECK(sampleLight_rejoinBackoff(NULL) < 0);
#endif
#ifdef C01Z_LINK_RECOVERY
    stored = 1; /* old build: request was never proven */
    c01z_light_settings_load();
    CHECK(stored == 0 && trial_active && !c01z_coordinator_only);
    c01z_light_settings_load(); /* reboot during the trial */
    CHECK(stored == 0 && !trial_active && !c01z_coordinator_only);
    /* A reply to a probe sent via the old router can arrive after the join. */
    fresh = 1;
    c01z_link_poll(2000);
    fresh = 0;
    parent = 0x1234;
    c01z_link_poll(4000);
    CHECK(waiting && !probed_direct);
    CHECK(c01z_light_setting_write(4, &on, 1) == ZCL_STA_SUCCESS);
    parent = 0;
    zbdemo_bdbCommissioningCb(BDB_COMMISSION_STA_SUCCESS, NULL);
    desc.seq_num = rsp.seq_num = seq;
    c01z_link_response(&rsp);
    CHECK(trial_active && stored == 0);
    CHECK(c01z_light_setting_write(4, &off, 1) == ZCL_STA_SUCCESS);
#endif
    stored = 2;
    c01z_light_settings_load();
    CHECK(!c01z_coordinator_only);
#endif
#ifdef C01Z_LINK_RECOVERY
    CHECK(test_link_recovery() == 0);
#ifdef C01Z_PARENT_POLICY
    c01z_coordinator_only = 1;
    CHECK(test_link_recovery() == 0);
    CHECK(c01z_coordinator_only == 1);
    tl_zb_addition_neighbor_entry_t router = {.addrMode = ZB_ADDR_16BIT_DEV_OR_BROADCAST, .shortAddr = 0x91ec};
    CHECK(__wrap_tl_zbAdditionNeighborTableUpdate(&router) == NWK_STATUS_INVALID_REQUEST);
#endif
#endif
    return 0;
}
