/* Real 0.6 services and On/Off dispatch with a simulated coordinator and NV. */
#include "tl_common.h"
#include "zb_api.h"
#include "bdb.h"
#include "zcl_include.h"
#include "ota.h"
#include "sampleLight.h"
#include "sampleLightCtrl.h"
#include "c01z_public.h"
#include "c01z_diag.h"
#include "c01z_service.h"

extern int puts(const char *);
extern void exit(int);
#define CHECK(x) do { if (!(x)) { puts("Service test failed: " #x); exit(1); } } while (0)
static u8 joined = 1, queue_busy, refuse_report, sent_on, sent_level, reads, report_count;
static u8 nv_policy = 0xff, nv_record[sizeof(c01z_incident_t)], saves, fail_save;
static u16 applied;
static u32 sent_seconds = 0xffffffff;
static u8 gate;
u8 zcl_seqNum, zcl_attr_imageUpgradeStatus;
zcl_sceneAttr_t g_zcl_sceneAttrs;
zcl_levelAttr_t g_zcl_levelAttrs;
zcl_onOffAttr_t g_zcl_onOffAttrs;
#undef reg_pwm_cmp
#undef reg_pwm_max
#undef reg_pwm_enable
#define reg_pwm_cmp(id) applied
#define reg_pwm_max(id) 48000
#define reg_pwm_enable (gate ? BIT(PWM4_ID) : 0)
#define zb_getParentShortAddr() 0x1234
#define zb_isDeviceJoinedNwk() joined
#define zdo_ifZdoNwkManagerIdle() (!queue_busy)
#undef BDB_STATE_GET
#define BDB_STATE_GET() BDB_STATE_IDLE
#undef TL_ZB_TIMER_SCHEDULE
#define TL_ZB_TIMER_SCHEDULE(cb, data, ms) ((ev_timer_event_t *)1)
#undef TL_ZB_TIMER_CANCEL
#define TL_ZB_TIMER_CANCEL(handle) (*(handle) = NULL)
#include "c01z_service.c"
#include "zcl_onOffCb.c"
#include "zcl_levelCb.c"
#include "host_level_update.inc"

bool c01z_rejoin_timer_active(void) { return FALSE; }
void c01z_refresh_level(void) { applied = g_zcl_levelAttrs.curLevel; }
static u32 command_delay;
u32 c01z_millis(void) { return now_ms + command_delay; }
void c01z_fade_two_stage_off(bool dim_up) {}
u8 c01z_fade_switch_level(void) { return 0; }
void c01z_fade_stop(void) {}
void c01z_fade_to(u8 level, u16 tenths, bool with_onoff) {} /* fade_test captures PWM */
void light_refresh(lightSta_e state) { gate = g_zcl_onOffAttrs.onOff; }
void c01z_diag_command(u8 cluster, u8 cmd, u8 seq) { c01z_service_command(cluster,cmd,seq); }

nv_sts_t nv_flashWriteNew(u8 single, u16 module, u8 item, u16 len, u8 *data)
{
    CHECK(single && module == NV_MODULE_APP);
    if (fail_save) return NV_ITEM_NOT_FOUND;
    if (item == POLICY_ITEM && len == 1) nv_policy = *data;
    else { CHECK(item == INCIDENT_ITEM && len == sizeof(nv_record)); ++saves; memcpy(nv_record,data,len); }
    return NV_SUCC;
}
nv_sts_t nv_flashReadNew(u8 single, u8 module, u8 item, u16 len, u8 *data)
{
    CHECK(single && module == NV_MODULE_APP);
    if (item == POLICY_ITEM && len == 1 && nv_policy != 0xff) *data = nv_policy;
    else if (item == INCIDENT_ITEM && len == sizeof(nv_record) && saves) memcpy(data,nv_record,len);
    else return NV_ITEM_NOT_FOUND;
    return NV_SUCC;
}
status_t zcl_read(u8 src, epInfo_t *dst, u16 cluster, u16 manuf, u8 disable, u8 dir, u8 seq, zclReadCmd_t *cmd)
{
    CHECK(src == 1 && !dst->dstAddr.shortAddr && dst->dstEp == 1 && cluster == ZCL_CLUSTER_GEN_TIME);
    CHECK(!manuf && cmd->numAttr == 1 && cmd->attrID[0] == 7);
    ++reads;
    return 0;
}
status_t zcl_report(u8 src, epInfo_t *dst, u8 disable, u8 dir, u8 seq, u16 manuf, u16 cluster, u16 attr, u8 type, u8 *data)
{
    CHECK(dst->dstEp == 1 && !dst->dstAddr.shortAddr && dst->txOptions & APS_TX_OPT_ACK_TX);
    if (cluster == C01Z_DIAG_CLUSTER) {
        CHECK(attr == 19 && type == ZCL_DATA_TYPE_UINT32);
        memcpy(&sent_seconds, data, sizeof(sent_seconds));
        return ZCL_STA_SUCCESS;
    }
    ++report_count;
    if (cluster == ZCL_CLUSTER_GEN_ON_OFF) sent_on = *data;
    else { CHECK(cluster == ZCL_CLUSTER_GEN_LEVEL_CONTROL); sent_level = *data; }
    return refuse_report ? ZCL_STA_INSUFFICIENT_SPACE : ZCL_STA_SUCCESS;
}

static void plain(u8 command)
{
    zclIncomingAddrInfo_t from = {.dstEp = 1, .seqNum = 42};
    sampleLight_onOffCb(&from, command, NULL);
}

int main(void)
{
    u8 yes = 1;
    CHECK(!c01z_plain_on_level());
    CHECK(c01z_daily_set(&yes,1) == ZCL_STA_SUCCESS && nv_policy == 1);
    plain(ZCL_CMD_ONOFF_ON);
    CHECK(gate && applied == 76);
    c01z_service_poll(1000);
    CHECK(reads == 1);
    u32 local = 7 * 3600 - 1;
    u8 data[8] = {7,0,0,ZCL_DATA_TYPE_UINT32};
    memcpy(data+4,&local,4);
    apsdeDataInd_t incoming = {0};
    incoming.indInfo.dst_ep = incoming.indInfo.src_ep = 1;
    zclIncoming_t msg = {.msg=&incoming, .pData=data, .dataLen=8};
    msg.hdr.seqNum = time_seq;
    msg.hdr.frmCtrl.bf.dir = ZCL_FRAME_SERVER_CLIENT_DIR;
    incoming.indInfo.src_short_addr = 42;
    c01z_time_response(&msg);
    CHECK(!clock_valid);
    incoming.indInfo.src_short_addr = 0;
    c01z_time_response(&msg);
    CHECK(clock_valid && c01z_plain_on_level() == 76);
    joined = 0; /* coordinator goes offline just before the hour */
    c01z_service_poll(2000);
    CHECK(c01z_plain_on_level() == 178);
    g_zcl_levelAttrs.curLevel = 254;
    plain(ZCL_CMD_ONOFF_ON);
    CHECK(g_zcl_levelAttrs.curLevel == 254);
    plain(ZCL_CMD_ONOFF_OFF);
    plain(ZCL_CMD_ONOFF_TOGGLE);
    CHECK(applied == 178 && gate);
    u32 midnight = 2000 + (24 - 7) * 3600000u;
    c01z_service_poll(midnight);
    CHECK(c01z_plain_on_level() == 76);
    joined = 1;
    c01z_service_reply(FALSE);
    c01z_service_failure(INCIDENT_APS, 0xe9);
    c01z_service_poll(midnight+1);
    CHECK(saves == 1 && !c01z_incident.recovered && c01z_incident.command == ZCL_CMD_ONOFF_TOGGLE);
    CHECK(c01z_incident.compare == 178 && c01z_incident.parent == 0x1234 && c01z_incident.last_reply_ms == midnight);
    plain(ZCL_CMD_ONOFF_OFF);
    g_zcl_levelAttrs.curLevel = 19;
    c01z_service_rejoin_status(0);
    c01z_service_reply(TRUE);
    c01z_service_poll(midnight+2);
    CHECK(!sent_on && sent_level == 19 && saves == 2);
    memset(&c01z_incident,0,sizeof(c01z_incident));
    c01z_daily_enabled = 0;
    c01z_service_load();
    CHECK(c01z_incident.recovered && c01z_incident.recovery_status == 0 && c01z_daily_enabled);
    refuse_report = 1;
    c01z_service_failure(INCIDENT_REPORT, 0x89);
    for (unsigned i = 0; i < 100; ++i) c01z_service_poll(midnight+5000+i*1000);
    CHECK(saves == 2 && need_reports && report_count < 50);
    u8 previous = report_count;
    zcl_attr_imageUpgradeStatus = IMAGE_UPGRADE_STATUS_DOWNLOAD_IN_PROGRESS;
    c01z_service_poll(midnight+200000);
    CHECK(report_count == previous);
    zcl_attr_imageUpgradeStatus = IMAGE_UPGRADE_STATUS_NORMAL;
    refuse_report = 0;
    c01z_service_poll(midnight+200100);
    CHECK(report_count == previous+2 && !need_reports);
    u8 no = 0;
    fail_save = 1;
    CHECK(c01z_daily_set(&no,1) == ZCL_STA_FAILURE && c01z_daily_enabled);
    fail_save = 0;
    CHECK(c01z_daily_set(&no,1) == ZCL_STA_SUCCESS && c01z_plain_on_level() == 0);
    /* Counter rollover one second before 07:00 while the radio is offline. */
    joined = 0;
    c01z_daily_enabled = 1;
    now_ms = clock_tick = 0xffffff00u;
    seconds_of_day = 25199;
    c01z_service_poll(now_ms + 1000);
    CHECK(c01z_plain_on_level() == 178);
    u32 seconds = 2;
    for (int on = 0; on < 2; ++on) {
        plain(on ? ZCL_CMD_ONOFF_ON : ZCL_CMD_ONOFF_OFF);
        CHECK(c01z_countdown_set((u8 *)&seconds, 4) == ZCL_STA_SUCCESS);
        c01z_service_poll(now_ms + 1000);
        CHECK(c01z_countdown_seconds == 1 && gate == on);
        c01z_service_poll(now_ms + 2000);
        CHECK(!c01z_countdown_seconds && gate != on);
        c01z_service_poll(now_ms + 3000);
        CHECK(gate != on);
    }
    joined = 1;
    c01z_service_poll(now_ms + 5000);
    CHECK(sent_seconds == 0 && !countdown_changed && sent_on == gate);
    joined = 0;
    now_ms = 0xffffff00u;
    c01z_countdown_set((u8 *)&seconds, 4);
    c01z_service_poll(now_ms + 1000);
    CHECK(c01z_countdown_seconds == 1);
    c01z_countdown_set((u8 *)&seconds, 4);
    c01z_service_poll(now_ms + 1000);
    CHECK(c01z_countdown_seconds == 1);
    u32 invalid = 86401;
    CHECK(c01z_countdown_set((u8 *)&invalid,4) == ZCL_STA_INVALID_VALUE && c01z_countdown_seconds == 1);
    CHECK(c01z_countdown_set(NULL,0) == ZCL_STA_MALFORMED_COMMAND);
    for (u8 cmd = 0; cmd <= 2; ++cmd) {
        c01z_countdown_set((u8 *)&seconds,4);
        plain(cmd);
        CHECK(!c01z_countdown_seconds);
    }
    plain(ZCL_CMD_ONOFF_ON);
    g_zcl_levelAttrs.curLevel = 111;
    move_t move = {.moveMode=LEVEL_MOVE_DOWN, .rate=60};
    sampleLight_moveProcess(ZCL_CMD_LEVEL_MOVE, &move);
    CHECK(levelTimerEvt && g_zcl_levelAttrs.remainingTime);
    seconds = 1;
    c01z_countdown_set((u8 *)&seconds,4);
    c01z_service_poll(now_ms + 1000);
    CHECK(!gate && !levelTimerEvt && !g_zcl_levelAttrs.remainingTime);
    seconds = 1;
    command_delay = 200;
    c01z_countdown_set((u8 *)&seconds,4);
    command_delay = 0;
    c01z_service_poll(now_ms + 1000);
    CHECK(c01z_countdown_seconds == 1 && !gate);
    c01z_service_poll(now_ms + 200);
    CHECK(!c01z_countdown_seconds && gate);
    seconds = 86400;
    CHECK(c01z_countdown_set((u8 *)&seconds,4) == ZCL_STA_SUCCESS);
    seconds = 0;
    CHECK(c01z_countdown_set((u8 *)&seconds,4) == ZCL_STA_SUCCESS && !c01z_countdown_seconds);
    zcl_onoff_onWithTimeOffCmd_t timed = {.onTime=2,.offWaitTime=0};
    plain(ZCL_CMD_ONOFF_OFF);
    sampleLight_onoff_onWithTimedOffProcess(&timed);
    CHECK(gate);
    sampleLight_onWithTimedOffTimerCb(NULL);
    sampleLight_onWithTimedOffTimerCb(NULL);
    CHECK(!gate);
    puts("Verified offline countdown in both directions, replacement, cancellation, wrap, range and timed Off.");
    puts("Verified local time, day/night transitions, plain On, incident persistence, bounded writes and current-state replay.");
    return 0;
}
