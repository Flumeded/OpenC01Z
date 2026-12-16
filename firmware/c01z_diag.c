#include "tl_common.h"
#include "zb_api.h"
#include "c01z_diag.h"
#ifdef C01Z_DIRECT_LQI
#include "c01z_service.h"
#endif
#ifdef C01Z_SLOT
#include "trial.h"
#include "version_cfg.h"
#endif

static u32 commands, pwm_updates, reports_ok, reports_failed, aps_ok, aps_failed;
static u16 compare_ticks, period_ticks;
static u8 output_enabled;

// A ZCL octet string. Byte zero is the current length of the payload.
enum { EVENT_BYTES = 4, HISTORY_BYTES = 32 };
static u8 history[1 + HISTORY_BYTES];
#ifdef C01Z_PUBLIC
#include "c01z_public.h"
#ifdef C01Z_PARENT_POLICY
static u16 parent_address = 0xffff;
#endif
static u8 timeline[49];  /* six events of (u32 millis, kind, arg0, arg1, arg2) */
static u32 millis, last_tick, pwm_tick;
static u8 pwm_pending;
static u16 revision = 2;
static void advance_time(void)
{
    u32 elapsed_ms = (u32)(clock_time() - last_tick) / SYSTEM_TIMER_TICK_1MS;
    last_tick += elapsed_ms * SYSTEM_TIMER_TICK_1MS;
    millis += elapsed_ms;
}
#ifdef C01Z_DIRECT_LQI
u32 c01z_millis(void)
{
    advance_time();
    return millis;
}
#endif
#else
static u16 revision = 1;
#endif

#ifdef C01Z_GPIO_LOG
/* Byte n describes ZTU pad n: bit 7 is its level, bits 0..6 count edges. */
static u8 gpio_status[21] = {20};
#endif

#define READ_ATTR(id, type, var) {id, type, ACCESS_CONTROL_READ, (u8 *)&(var)}
const zclAttrInfo_t c01z_diag_attrs[C01Z_DIAG_ATTR_COUNT] = {
    READ_ATTR(0, ZCL_DATA_TYPE_UINT32, commands),
    READ_ATTR(1, ZCL_DATA_TYPE_UINT32, pwm_updates),
    READ_ATTR(2, ZCL_DATA_TYPE_UINT16, compare_ticks),
    READ_ATTR(3, ZCL_DATA_TYPE_BOOLEAN, output_enabled),
    READ_ATTR(4, ZCL_DATA_TYPE_UINT32, reports_ok),
    READ_ATTR(5, ZCL_DATA_TYPE_UINT32, reports_failed),
    READ_ATTR(6, ZCL_DATA_TYPE_UINT32, aps_ok),
    READ_ATTR(7, ZCL_DATA_TYPE_UINT32, aps_failed),
    READ_ATTR(8, ZCL_DATA_TYPE_OCTET_STR, history),
    READ_ATTR(9, ZCL_DATA_TYPE_UINT16, period_ticks),
#ifdef C01Z_GPIO_LOG
    READ_ATTR(10, ZCL_DATA_TYPE_OCTET_STR, gpio_status),
#endif
#ifdef C01Z_PUBLIC
    READ_ATTR(11, ZCL_DATA_TYPE_OCTET_STR, timeline),
    READ_ATTR(12, ZCL_DATA_TYPE_UINT8, c01z_floor),
    READ_ATTR(13, ZCL_DATA_TYPE_UINT16, c01z_pwm_hz),
#ifdef C01Z_PARENT_POLICY
    READ_ATTR(14, ZCL_DATA_TYPE_BOOLEAN, c01z_coordinator_only),
    READ_ATTR(15, ZCL_DATA_TYPE_UINT16, parent_address),
#ifdef C01Z_PARENT_TRACE
    READ_ATTR(16, ZCL_DATA_TYPE_OCTET_STR, c01z_parent_trace),
#endif
#endif
#endif
#ifdef C01Z_DIRECT_LQI
    READ_ATTR(17, ZCL_DATA_TYPE_BOOLEAN, c01z_daily_enabled),
    READ_ATTR(18, ZCL_DATA_TYPE_OCTET_STR, c01z_incident),
    READ_ATTR(19, ZCL_DATA_TYPE_UINT32, c01z_countdown_seconds),
#endif
    READ_ATTR(ZCL_ATTRID_GLOBAL_CLUSTER_REVISION, ZCL_DATA_TYPE_UINT16, revision)
};

static status_t unsupported_command(zclIncoming_t *message)
{
#ifdef C01Z_SLOT
    /* Explicit, version-bound commit from the coordinator after a field test. */
    if (message->hdr.cmd == 1 && message->addrInfo.srcAddr == 0 &&
        message->addrInfo.dstEp == 1 && !message->addrInfo.dirCluster &&
        message->dataLen == 4 && message->pData) {
        u32 version;
        memcpy(&version, message->pData, 4);
        if (version == FILE_VERSION && trial_confirm()) return ZCL_STA_SUCCESS;
        return ZCL_STA_FAILURE;
    }
#elif defined(C01Z_PUBLIC)
    if (message && message->addrInfo.srcAddr == 0 && message->addrInfo.dstEp == 1 &&
        !message->addrInfo.dirCluster)
        return c01z_light_setting_write(message->hdr.cmd, message->pData, message->dataLen);
#else
    (void)message;
#endif
    return ZCL_STA_UNSUP_CLUSTER_COMMAND;
}

status_t c01z_diag_register(u8 ep, u16 manufacturer, u8 count,
                            const zclAttrInfo_t attrs[], cluster_forAppCb_t cb)
{
    return zcl_registerCluster(ep, C01Z_DIAG_CLUSTER, manufacturer, count, attrs, unsupported_command, cb);
}

static void record(u8 kind, u8 cluster, u8 detail, u8 transaction)
{
    u8 used = history[0];
    if (used == HISTORY_BYTES) {
        for (u8 i = 0; i < HISTORY_BYTES - EVENT_BYTES; ++i)
            history[1 + i] = history[1 + i + EVENT_BYTES];
        used -= EVENT_BYTES;
    }
    u8 *event = &history[1 + used];
    event[0] = kind;
    event[1] = cluster;
    event[2] = detail;
    event[3] = transaction;
    history[0] = used + EVENT_BYTES;
#ifdef C01Z_PUBLIC
    if (kind != 5) {
        advance_time();
        u8 n = timeline[0];
        if (n == sizeof(timeline) - 1) {
            for (unsigned i = 1; i <= n - 8; ++i) timeline[i] = timeline[i + 8];
            n -= 8;
        }
        memcpy(timeline + 1 + n, &millis, 4);
        memcpy(timeline + 5 + n, event, 4);
        timeline[0] = n + 8;
    }
#endif
}

#ifdef C01Z_GPIO_LOG
void c01z_diag_boot(u8 count)
{
    record(6, count, 0, 0);
}

/* Only bonded general-purpose pads. SWS, PWM, power and RST are excluded. */
static const struct { u16 pin; u8 pad; } observed[] = {
    {GPIO_PD3,1}, {GPIO_PD7,2}, {GPIO_PC0,3}, {GPIO_PB6,5},
    {GPIO_PA0,6}, {GPIO_PA1,7}, {GPIO_PC2,8}, {GPIO_PC3,9},
    {GPIO_PD2,10}, {GPIO_PB5,12}, {GPIO_PB1,15}, {GPIO_PB7,16},
    {GPIO_PC4,17}, {GPIO_PC1,19}, {GPIO_PD4,20}
};

void c01z_diag_gpio_poll(void)
{
    enum { PAD_COUNT = sizeof(observed) / sizeof(observed[0]) };
    static u8 initialized, baseline, consecutive[PAD_COUNT];
    static u32 tick;
    if (!initialized) {
        for (unsigned i = 0; i < PAD_COUNT; ++i)
            gpio_set_input_en(observed[i].pin, 1);
        initialized = 1;
        tick = clock_time();
        return;
    }
    if (!clock_time_exceed(tick, 10000)) return;
    tick = clock_time();
    u8 ports[4];
    gpio_read_all(ports);
    for (unsigned i = 0; i < PAD_COUNT; ++i) {
        u16 pin = observed[i].pin;
        u8 pad = observed[i].pad;
        u8 high = !!(ports[pin >> 8] & (pin & 0xff));
        if (!baseline) {
            gpio_status[pad] = high << 7;
        } else if ((gpio_status[pad] >> 7) == high) {
            consecutive[i] = 0;
        } else if (++consecutive[i] == 3) {
            u8 count = (gpio_status[pad] + 1) & 0x7f;
            gpio_status[pad] = (high << 7) | count;
            consecutive[i] = 0;
            record(5, pad, high, count);
        }
    }
    baseline = 1;
}
#endif

void c01z_diag_command(u8 cluster, u8 command, u8 transaction)
{
#ifdef C01Z_DIRECT_LQI
    c01z_service_command(cluster, command, transaction);
#endif
    commands++;
    record(1, cluster, command, transaction);
}

void c01z_diag_pwm(void)
{
    pwm_updates++;
    compare_ticks = reg_pwm_cmp(PWM4_ID);
    period_ticks = reg_pwm_max(PWM4_ID);
    output_enabled = !!(reg_pwm_enable & BIT(PWM4_ID));
#ifdef C01Z_PUBLIC
    if (!pwm_pending) record(7, output_enabled, compare_ticks & 255, compare_ticks >> 8);
    pwm_pending = 1;
    pwm_tick = clock_time();
#endif
}

static bool light_cluster(u16 cluster)
{
    return cluster == ZCL_CLUSTER_GEN_ON_OFF || cluster == ZCL_CLUSTER_GEN_LEVEL_CONTROL;
}

void c01z_diag_report(u16 cluster, u8 status)
{
    if (!light_cluster(cluster)) return;
    if (status == ZCL_STA_SUCCESS) reports_ok++;
    else reports_failed++;
#ifdef C01Z_DIRECT_LQI
    if (status != ZCL_STA_SUCCESS) c01z_service_failure(INCIDENT_REPORT, status);
#endif
    record(2, cluster, status, 0);
}

void c01z_diag_confirm(void *arg)
{
    const apsdeDataConf_t *cnf = arg;
    if (!light_cluster(cnf->clusterId)) return;
    if (cnf->status == APS_STATUS_SUCCESS) aps_ok++;
    else aps_failed++;
#ifdef C01Z_DIRECT_LQI
    if (cnf->status != APS_STATUS_SUCCESS) c01z_service_failure(INCIDENT_APS, cnf->status);
#endif
    record(3, cnf->clusterId, cnf->status, cnf->apsCnt);
}

void c01z_diag_network(u8 status)
{
    record(4, 0, status, 0);
}

#ifdef C01Z_PUBLIC
void c01z_diag_commissioning(u8 status)
{
    record(9, 0, status, 0);
}

#ifdef C01Z_LINK_RECOVERY
#include "c01z_link.h"
void c01z_diag_link(u8 event, u8 detail, u8 seq)
{
#ifdef C01Z_DIRECT_LQI
    if (event == LINK_TIMEOUT) c01z_service_failure(INCIDENT_TIMEOUT, detail);
    if (event == LINK_LOCAL_FAILURE) c01z_service_failure(INCIDENT_REFUSAL, detail);
    if (event == LINK_SECURE_REJOIN) c01z_service_rejoin_status(detail);
#endif
    record(10, event, detail, seq);
}
#endif

void c01z_diag_poll(void)
{
    advance_time();
#ifdef C01Z_DIRECT_LQI
    c01z_service_poll(millis);
#endif
#ifdef C01Z_LINK_RECOVERY
    c01z_link_poll(millis);
#endif
#ifdef C01Z_PARENT_POLICY
    static u32 last_parent_sample;
    if (millis - last_parent_sample >= 1000) {
        last_parent_sample = millis;
        parent_address = zb_isDeviceJoinedNwk() ? zb_getParentShortAddr() : 0xffff;
    }
#endif
    if (pwm_pending && clock_time_exceed(pwm_tick, 150000)) {
        pwm_pending = 0;
        record(8, output_enabled, compare_ticks & 255, compare_ticks >> 8);
    }
}
#endif
