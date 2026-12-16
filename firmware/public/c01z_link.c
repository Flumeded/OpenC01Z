#include "tl_common.h"
#include "c01z_link.h"
#include "bdb.h"
#include "zcl_include.h"
#include "ota.h"

#ifdef C01Z_DIRECT_LQI
#include "c01z_service.h"
#endif
#ifdef C01Z_PARENT_POLICY
#include "c01z_public.h"
static bool probed_direct;

void c01z_link_begin_parent_trial(void)
{
    probed_direct = FALSE;
    c01z_link_hint();
}
#endif

/* Milliseconds from the application's wrapping monotonic clock. */
enum { PROBE_INTERVAL = 15000, RESPONSE_WINDOW = 6000, MAX_BACKOFF = 120000 };
static u32 last_poll, next_probe, next_rejoin, backoff = 15000;
static u8 seq, misses;
#ifdef C01Z_DIRECT_LQI
static u8 local_failures;
#endif
static bool waiting, requested, armed, cooldown;

void c01z_link_hint(void)
{
    requested = TRUE;
}

void c01z_link_response(const zdo_zdpDataInd_t *ind)
{
    if (!waiting || !ind || ind->src_addr || ind->clusterId != NODE_DESC_RSP_CLID ||
        ind->seq_num != seq || ind->status != ZDO_SUCCESS || !ind->zpdu ||
        ind->length < sizeof(zdo_node_descript_resp_t)) return;
    const zdo_node_descript_resp_t *rsp = (const zdo_node_descript_resp_t *)ind->zpdu;
    if (rsp->nwk_addr_interest || rsp->seq_num != seq || rsp->status != ZDO_SUCCESS ||
        (s32)(last_poll - next_probe) >= 0) return;
#ifdef C01Z_PARENT_POLICY
    if (probed_direct) c01z_parent_trial_confirm();
#endif
#ifdef C01Z_DIRECT_LQI
    c01z_service_reply(misses || cooldown || local_failures);
    local_failures = 0;
#endif
    if (misses || cooldown) c01z_diag_link(LINK_VERIFIED, misses, seq);
    waiting = requested = cooldown = FALSE;
    misses = 0;
    backoff = 15000;
    next_probe = last_poll + PROBE_INTERVAL;
}

static void secure_rejoin(u32 now)
{
    if (cooldown && (s32)(now - next_rejoin) < 0) return;
    cooldown = TRUE;
    next_rejoin = now + backoff + (zb_random() & 1023);
    if (backoff < MAX_BACKOFF) backoff *= 2;
    zb_rejoinSecModeSet(REJOIN_SECURITY);
    u8 status = zb_rejoinReq(zb_apsChannelMaskGet(), g_bdbAttrs.scanDuration);
    c01z_diag_link(LINK_SECURE_REJOIN, status, seq);
}

void c01z_link_poll(u32 now)
{
    if (now - last_poll < 100) return;
    last_poll = now;
#ifdef C01Z_PARENT_POLICY
    c01z_parent_trial_poll(now);
#endif
    if (zb_isDeviceFactoryNew()) {
#ifdef C01Z_DIRECT_LQI
        local_failures = 0;
#endif
        waiting = requested = armed = cooldown = FALSE;
        misses = 0;
        backoff = 15000;
        next_probe = now + 1000;
        return;
    }
    if (BDB_STATE_GET() != BDB_STATE_IDLE || !zdo_ifZdoNwkManagerIdle() ||
        c01z_rejoin_timer_active() || zcl_attr_imageUpgradeStatus != IMAGE_UPGRADE_STATUS_NORMAL) {
        waiting = FALSE;
        next_probe = now + 1000;
        return;
    }
    if (!zb_isDeviceJoinedNwk()) {
        waiting = FALSE;
        if (armed) secure_rejoin(now);
        return;
    }
    armed = TRUE;
    if (requested) {
        requested = FALSE;
        if (!waiting && !misses && !cooldown) next_probe = now;
    }
    if ((s32)(now - next_probe) < 0) return;
    if (waiting) {
        waiting = FALSE;
        if (misses < 255) ++misses;
        c01z_diag_link(LINK_TIMEOUT, misses, seq);
        next_probe = now + 1000 + (zb_random() & 511);
#if ZB_ROUTER_ROLE
        if (misses == 2) {
            nlme_routeDisc_req_t route = {.dstAddrMode = ZB_ADDR_16BIT_DEV_OR_BROADCAST, .dstAddr = 0};
            u8 status = zb_routeDiscReq(&route);
            c01z_diag_link(LINK_ROUTE_DISCOVERY, status, seq);
            next_probe = now + RESPONSE_WINDOW;
            return;
        }
#endif
        if (misses >= 2) secure_rejoin(now);
        return;
    }
    zdo_node_descriptor_req_t request = {.nwk_addr_interest = 0};
    /* Observe the response in zdp_serverCmdHandler. A lost probe must not occupy
     * an SDK callback slot while the coordinator is unreachable. */
#ifdef C01Z_PARENT_POLICY
    probed_direct = c01z_parent_trial_direct();
#endif
    u8 status = zb_zdoNodeDescReq(0, &request, &seq, NULL);
    waiting = status == ZDO_SUCCESS;
#ifdef C01Z_PARENT_TRACE
    if (probed_direct && waiting && c01z_parent_trace.direct_probes < 255)
        ++c01z_parent_trace.direct_probes;
#endif
    next_probe = now + (waiting ? RESPONSE_WINDOW : 3000);
    if (!waiting) c01z_diag_link(LINK_LOCAL_FAILURE, status, seq);
#ifdef C01Z_DIRECT_LQI
    if (waiting) {
        local_failures = 0;
    } else {
        if (local_failures < 255) ++local_failures;
        /* A full local queue often clears without radio repair. Give resource
         * failures longer to drain than an explicitly lost network. */
        u8 threshold = status == ZDO_NETWORK_LOST ? 2 :
            (status == ZDO_TABLE_FULL || status == ZDO_INSUFFICIENT_SPACE ? 6 : 4);
        if (local_failures >= threshold) {
            secure_rejoin(now);
            next_probe = now + 15000;
        }
    }
#endif
}
