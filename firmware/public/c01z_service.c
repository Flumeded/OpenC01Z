#ifdef C01Z_DIRECT_LQI
#include "tl_common.h"
#include "zb_api.h"
#include "bdb.h"
#include "c01z_service.h"
#include "ota.h"
#include "sampleLight.h"
#include "c01z_link.h"
#include "c01z_public.h"
#include "c01z_diag.h"

/* Both records use the SDK's journaled single-item NV API. */
enum { POLICY_ITEM = 0x92, INCIDENT_ITEM = 0x93, WRITE_INTERVAL = 600000 };
u8 c01z_daily_enabled;
c01z_incident_t c01z_incident;
static u8 command_cluster, command_id, transaction;
static u32 now_ms, last_reply, last_save;
static bool incident_open, save_pending, saved_once, finish_checkpoint, replied, need_reports;
static bool clock_valid, time_requested;
static u32 clock_tick, seconds_of_day, sync_delay_ms, requested_at, report_delay_ms;
static u8 time_seq;
u32 c01z_countdown_seconds;
static u32 countdown_deadline;
static bool countdown_changed;

void c01z_countdown_cancel(void)
{
    if (c01z_countdown_seconds) countdown_changed = TRUE;
    c01z_countdown_seconds = 0;
}

u8 c01z_countdown_set(const u8 *data, u16 length)
{
    if (!data || length != 4) return ZCL_STA_MALFORMED_COMMAND;
    u32 seconds;
    memcpy(&seconds, data, sizeof(seconds));
    if (seconds > 86400) return ZCL_STA_INVALID_VALUE;
    countdown_changed = TRUE;
    c01z_countdown_seconds = seconds;
    countdown_deadline = c01z_millis() + seconds * 1000;
    return ZCL_STA_SUCCESS;
}

static void countdown_poll(u32 now)
{
    if (!c01z_countdown_seconds) return;
    s32 remaining = (s32)(countdown_deadline - now);
    if (remaining > 0) {
        c01z_countdown_seconds = ((u32)remaining + 999) / 1000;
        return;
    }
    c01z_countdown_cancel();
    sampleLight_switch(ZCL_CMD_ONOFF_TOGGLE, TRUE);
    need_reports = TRUE;
}

void c01z_service_load(void)
{
    u8 setting;
    if (nv_flashReadNew(1, NV_MODULE_APP, POLICY_ITEM, 1, &setting) == NV_SUCC && setting == 1)
        c01z_daily_enabled = 1;
    c01z_incident_t saved;
    if (nv_flashReadNew(1, NV_MODULE_APP, INCIDENT_ITEM, sizeof(saved), (u8 *)&saved) == NV_SUCC &&
        saved.format == 1 && saved.length == sizeof(saved) - 1)
        c01z_incident = saved;
}

u8 c01z_daily_set(const u8 *data, u16 length)
{
    if (!data || length != 1 || *data > 1) return ZCL_STA_INVALID_VALUE;
    if (*data == c01z_daily_enabled) return ZCL_STA_SUCCESS;
    u8 value = *data, check;
    if (nv_flashWriteNew(1, NV_MODULE_APP, POLICY_ITEM, 1, &value) != NV_SUCC ||
        nv_flashReadNew(1, NV_MODULE_APP, POLICY_ITEM, 1, &check) != NV_SUCC || check != value)
        return ZCL_STA_FAILURE;
    c01z_daily_enabled = value;
    sync_delay_ms = 0;
    return ZCL_STA_SUCCESS;
}

u8 c01z_plain_on_level(void)
{
    if (!c01z_daily_enabled) return 0;
    /* Choose the gentler preset after cold boot until local time arrives. */
    return !clock_valid || seconds_of_day < 7 * 3600 ? 76 : 178;
}

static epInfo_t coordinator(void)
{
    epInfo_t ep = {0};
    ep.dstAddrMode = APS_SHORT_DSTADDR_WITHEP;
    ep.dstEp = 1;
    ep.profileId = HA_PROFILE_ID;
    ep.txOptions = APS_TX_OPT_ACK_TX;
    return ep;
}

static void request_local_time(void)
{
    struct _attribute_packed_ { u8 count; u16 id; } read = {1, 7};
    epInfo_t ep = coordinator();
    time_seq = ZCL_SEQ_NUM;
    requested_at = now_ms;
    time_requested = zcl_read(1, &ep, ZCL_CLUSTER_GEN_TIME, MANUFACTURER_CODE_NONE, TRUE,
        ZCL_FRAME_CLIENT_SERVER_DIR, time_seq, (zclReadCmd_t *)&read) == ZCL_STA_SUCCESS;
    sync_delay_ms = 60000;
}

void c01z_time_response(zclIncoming_t *msg)
{
    if (!time_requested || now_ms - requested_at > 10000 || !msg->msg ||
        msg->msg->indInfo.src_short_addr || msg->msg->indInfo.src_ep != 1 || msg->msg->indInfo.dst_ep != 1 || msg->hdr.seqNum != time_seq ||
        msg->hdr.frmCtrl.bf.dir != ZCL_FRAME_SERVER_CLIENT_DIR || msg->dataLen != 8 || !msg->pData) return;
    const u8 *p = msg->pData;
    if (p[0] != 7 || p[1] || p[2] || (p[3] != ZCL_DATA_TYPE_UINT32 && p[3] != ZCL_DATA_TYPE_UTC)) return;
    u32 local;
    memcpy(&local, p + 4, sizeof(local));
    if (local == 0xffffffff) return;
    seconds_of_day = local % 86400;
    clock_tick = now_ms;
    clock_valid = TRUE;
    time_requested = FALSE;
    sync_delay_ms = 900000;
}

void c01z_service_command(u8 cluster, u8 command, u8 seq)
{
    command_cluster = cluster;
    command_id = command;
    transaction = seq;
}

void c01z_service_failure(u8 cause, u8 status)
{
    need_reports = TRUE;
    if (incident_open) return;
    incident_open = save_pending = TRUE;
    finish_checkpoint = FALSE;
    c01z_incident = (c01z_incident_t){
        .length = sizeof(c01z_incident) - 1, .format = 1, .cause = cause, .status = status,
        .command_cluster = command_cluster, .command = command_id, .transaction = transaction,
        .enabled = !!(reg_pwm_enable & BIT(PWM4_ID)), .compare = reg_pwm_cmp(PWM4_ID),
        .period = reg_pwm_max(PWM4_ID), .parent = zb_isDeviceJoinedNwk() ? zb_getParentShortAddr() : 0xffff,
        .last_reply_ms = replied ? last_reply : 0xffffffff, .incident_ms = now_ms,
        .recovery_status = 0xff
    };
}

void c01z_service_rejoin_status(u8 status)
{
    if (incident_open && c01z_incident.recovery_status != status) {
        c01z_incident.recovery_status = status;
        save_pending = TRUE;
    }
}

void c01z_service_reply(bool repaired)
{
    if (repaired || !replied || incident_open) {
        need_reports = TRUE;
        report_delay_ms = 0;
    }
    if (incident_open) {
        c01z_incident.recovered = 1;
        save_pending = TRUE;
        incident_open = FALSE;
    }
    last_reply = now_ms;
    replied = TRUE;
}

static void send_state(void)
{
    epInfo_t ep = coordinator();
    u8 on = g_zcl_onOffAttrs.onOff, level = g_zcl_levelAttrs.curLevel;
    u8 a = zcl_sendReportCmd(1, &ep, TRUE, ZCL_FRAME_SERVER_CLIENT_DIR,
        ZCL_CLUSTER_GEN_ON_OFF, ZCL_ATTRID_ONOFF, ZCL_DATA_TYPE_BOOLEAN, &on);
    u8 b = zcl_sendReportCmd(1, &ep, TRUE, ZCL_FRAME_SERVER_CLIENT_DIR,
        ZCL_CLUSTER_GEN_LEVEL_CONTROL, ZCL_ATTRID_LEVEL_CURRENT_LEVEL, ZCL_DATA_TYPE_UINT8, &level);
    if (a || b) c01z_service_failure(INCIDENT_REPORT, a ? a : b);
}

void c01z_service_poll(u32 now)
{
    u32 delta = now - now_ms;
    now_ms = now;
    sync_delay_ms = delta < sync_delay_ms ? sync_delay_ms - delta : 0;
    report_delay_ms = delta < report_delay_ms ? report_delay_ms - delta : 0;
    u32 elapsed = (now - clock_tick) / 1000;
    if (elapsed) {
        clock_tick += elapsed * 1000;
        seconds_of_day = (seconds_of_day + elapsed) % 86400;
    }
    countdown_poll(now);
    if (zcl_attr_imageUpgradeStatus != IMAGE_UPGRADE_STATUS_NORMAL || BDB_STATE_GET() != BDB_STATE_IDLE) return;
    bool save_outcome = finish_checkpoint && !incident_open;
    if (save_pending && (save_outcome || !saved_once || now - last_save >= WRITE_INTERVAL)) {
        finish_checkpoint = FALSE;
        if (!save_outcome) last_save = now;
        saved_once = TRUE;
        save_pending = nv_flashWriteNew(1, NV_MODULE_APP, INCIDENT_ITEM, sizeof(c01z_incident),
            (u8 *)&c01z_incident) != NV_SUCC;
        finish_checkpoint = !save_pending && incident_open;
    }
    if (!zb_isDeviceJoinedNwk() || !zdo_ifZdoNwkManagerIdle() || c01z_rejoin_timer_active()) return;
    if (c01z_daily_enabled && !sync_delay_ms) request_local_time();
    if (report_delay_ms || (!need_reports && !countdown_changed)) return;
    report_delay_ms = 5000;
    if (need_reports) {
        need_reports = FALSE;
        send_state();
    }
    if (countdown_changed) {
        epInfo_t ep = coordinator();
        countdown_changed = zcl_sendReportCmd(1, &ep, TRUE, ZCL_FRAME_SERVER_CLIENT_DIR,
            C01Z_DIAG_CLUSTER, 19, ZCL_DATA_TYPE_UINT32, (u8 *)&c01z_countdown_seconds) != ZCL_STA_SUCCESS;
    }
}
#endif
