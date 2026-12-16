/* Exercise the production Level and On/Off handlers with a clock and PWM capture. */
#include "tl_common.h"
#include "zb_api.h"
#include "zcl_include.h"
#include "sampleLight.h"
#include "sampleLightCtrl.h"
extern int puts(const char *message);
extern void exit(int status);
#define CHECK(c) do { if (!(c)) { puts("Fade check failed: " #c); exit(1); } } while (0)

static u32 ticks;
static u16 duty, peak_enabled_duty;
static u8 enabled;
zcl_sceneAttr_t g_zcl_sceneAttrs;
zcl_levelAttr_t g_zcl_levelAttrs;
zcl_onOffAttr_t g_zcl_onOffAttrs;

#undef clock_time
#define clock_time() ticks
#undef TL_ZB_TIMER_CANCEL
#define TL_ZB_TIMER_CANCEL(evt) (*(evt) = NULL)
#ifdef C01Z_DIRECT_LQI
#undef TL_ZB_TIMER_SCHEDULE
#define TL_ZB_TIMER_SCHEDULE(cb, arg, delay) NULL
#endif
#include "c01z_public.c"
#include "c01z_fade.c"
#include "zcl_levelCb.c"
#include "zcl_onOffCb.c"
#ifdef C01Z_DIRECT_LQI
#include "zcl_sceneCb.c"
#include "host_level_update.inc"
#endif

void drv_pwm_cfg(u8 channel, u16 cmp, u16 period)
{
    CHECK(channel == PWM4_ID && cmp <= period && period == C01Z_PWM_CLOCK_HZ / c01z_pwm_hz);
    duty = cmp;
    if (enabled && duty > peak_enabled_duty) peak_enabled_duty = duty;
}
void c01z_diag_pwm(void) {}
void light_refresh(lightSta_e state)
{
    if (state == LIGHT_STA_ON_OFF) {
        enabled = g_zcl_onOffAttrs.onOff;
        if (enabled && duty > peak_enabled_duty) peak_enabled_duty = duty;
    }
}
#ifdef C01Z_DIRECT_LQI
static u8 preset = 76;
u8 c01z_plain_on_level(void) { return preset; }
static unsigned countdown_cancels;
void c01z_countdown_cancel(void) { ++countdown_cancels; }
void c01z_refresh_level(void) { render((u16)g_zcl_levelAttrs.curLevel << 8); }
void c01z_diag_command(u8 cluster, u8 cmd, u8 seq) {}
#endif
static void advance(u32 ms)
{
    ticks += ms * SYSTEM_TIMER_TICK_1MS;
    c01z_fade_poll();
}
static void command(u8 level, u16 tenths, int with_onoff)
{
    moveToLvl_t request = {.level = level, .transitionTime = tenths};
    sampleLight_moveToLevelProcess(with_onoff ? ZCL_CMD_LEVEL_MOVE_TO_LEVEL_WITH_ON_OFF :
                                                ZCL_CMD_LEVEL_MOVE_TO_LEVEL, &request);
}

int main(void)
{
    ticks = 0xffff0000u;
    g_zcl_levelAttrs.curLevel = 76;
    command(76, 7, 1);
    CHECK(enabled && duty == 0);
    u16 previous = 0;
    int changes = 0;
    for (int i = 1; i <= 700; ++i) {
        advance(1);
        CHECK(duty >= previous);
        changes += duty != previous;
        previous = duty;
        CHECK(g_zcl_levelAttrs.remainingTime == (700 - i + 99) / 100);
    }
    CHECK(changes == 140 && duty == c01z_light_compare(76,48000));
    command(0, 7, 1);
    for (int i=1; i<=140; ++i) {
        advance(5);
        u16 actual = enabled ? duty : 0;
        CHECK(actual < previous);
        previous = actual;
    }
    CHECK(!enabled && !g_zcl_levelAttrs.remainingTime);
    command(1, 7, 1);
    advance(350);
    CHECK(enabled && duty > 0 && duty < c01z_light_compare(1,48000));
    advance(350);
    CHECK(enabled && duty == c01z_light_compare(1,48000));
    command(200, 7, 1);
    advance(233);
    previous = duty;
    command(8, 7, 1);
    CHECK(duty == previous);
    advance(140);
    CHECK(duty < previous);
#ifdef C01Z_DIRECT_LQI
    sampleLight_cancelLevelChange();
#else
    sampleLight_stopProcess(ZCL_CMD_LEVEL_STOP, NULL);
#endif
    previous = duty;
    advance(800);
    CHECK(!g_zcl_levelAttrs.remainingTime && duty == previous);
    command(254, 0, 1);
    CHECK(duty == 48000 && !g_zcl_levelAttrs.remainingTime);
    command(0, 7, 1);
    advance(95);
    sampleLight_onOffUpdate(ZCL_CMD_ONOFF_OFF);
    advance(1000);
    CHECK(!enabled && !g_zcl_levelAttrs.remainingTime);
    command(92, 0xffff, 0);
    CHECK(!enabled && g_zcl_levelAttrs.curLevel == 92);
    command(0, 0, 0);
    CHECK(!enabled && g_zcl_levelAttrs.curLevel == 1);
    command(255, 65534, 1);
    for (unsigned i = 0; i < 65; i++) advance(100000);
    CHECK(enabled && g_zcl_levelAttrs.remainingTime == 534);
    advance(53400);
    CHECK(duty == 48000 && g_zcl_levelAttrs.curLevel == 254 && !g_zcl_levelAttrs.remainingTime);
#ifdef C01Z_DIRECT_LQI
    zclIncomingAddrInfo_t from = {.dstEp = 1};
    sampleLight_onOffCb(&from, ZCL_CMD_ONOFF_OFF, NULL);
    command(254, 7, 1);
    CHECK(enabled && duty == 0); /* explicit targets bypass the plain-On preset */
    advance(700);
    CHECK(duty == 48000 && g_zcl_levelAttrs.curLevel == 254);
    sampleLight_onOffCb(&from, ZCL_CMD_ONOFF_ON, NULL);
    CHECK(duty == 48000);
    sampleLight_onOffCb(&from, ZCL_CMD_ONOFF_OFF, NULL);
    sampleLight_onOffCb(&from, ZCL_CMD_ONOFF_ON, NULL);
    CHECK(enabled && duty == c01z_light_compare(76,48000));
    for (int i = 0; i < 2; ++i) {
        preset = i ? 76 : 0;
        command(178, 0, 1);
        command(0, 7, 1);
        advance(250);
        command(0, 4, 1); /* repeated Off while fading */
        advance(400);
        CHECK(!enabled && g_zcl_levelAttrs.curLevel == 178);
        sampleLight_onOffCb(&from, ZCL_CMD_ONOFF_ON, NULL);
        CHECK(enabled && g_zcl_levelAttrs.curLevel == (i ? 76 : 178));
    }
    preset = 0;
    command(1, 0, 1);
    sampleLight_onOffCb(&from, ZCL_CMD_ONOFF_OFF, NULL);
    sampleLight_onOffCb(&from, ZCL_CMD_ONOFF_ON, NULL);
    CHECK(enabled && g_zcl_levelAttrs.curLevel == 1);
    command(111, 0, 1);
    zcl_onoff_offWithEffectCmd_t interrupted = {.effectId=0,.effectVariant=0};
    for (u8 cmd = 0; cmd <= 2; ++cmd) {
        command(178, 0, 1);
        sampleLight_onOffCb(&from, ZCL_CMD_OFF_WITH_EFFECT, &interrupted);
        advance(400);
        CHECK(g_zcl_levelAttrs.curLevel < 178);
        sampleLight_onOffCb(&from,cmd,NULL);
        CHECK(g_zcl_levelAttrs.curLevel == 178 && enabled == (cmd == ZCL_CMD_ONOFF_ON));
        sampleLight_onOffCb(&from,ZCL_CMD_ONOFF_ON,NULL);
        CHECK(enabled && duty == c01z_light_compare(178,48000));
    }
    command(111, 0, 1);
    unsigned before_effect = countdown_cancels;
    zcl_onoff_offWithEffectCmd_t effect = {.effectId=0, .effectVariant=0};
    CHECK(sampleLight_onOffCb(&from, ZCL_CMD_OFF_WITH_EFFECT, &effect) == ZCL_STA_SUCCESS);
    advance(400);
    CHECK(enabled && g_zcl_levelAttrs.curLevel < 111);
    advance(400);
    CHECK(!enabled);
    sampleLight_onOffCb(&from, ZCL_CMD_ON_WITH_RECALL_GLOBAL_SCENE, NULL);
    CHECK(enabled && g_zcl_levelAttrs.curLevel == 111);
    CHECK(countdown_cancels == before_effect);
    effect.effectVariant = 1;
    sampleLight_onOffCb(&from, ZCL_CMD_OFF_WITH_EFFECT, &effect);
    CHECK(!enabled && !g_zcl_levelAttrs.remainingTime);
    sampleLight_onOffCb(&from, ZCL_CMD_ON_WITH_RECALL_GLOBAL_SCENE, NULL);
    CHECK(enabled && g_zcl_levelAttrs.curLevel == 111);
    sampleLight_onOffCb(&from, ZCL_CMD_ONOFF_OFF, NULL);
    sampleLight_onOffCb(&from, ZCL_CMD_ON_WITH_RECALL_GLOBAL_SCENE, NULL);
    CHECK(!enabled); /* No saved global scene after an ordinary On/Off cycle. */
    sampleLight_onOffCb(&from, ZCL_CMD_ONOFF_ON, NULL);
    command(100, 0, 1);
    effect.effectVariant = 2;
    sampleLight_onOffCb(&from, ZCL_CMD_OFF_WITH_EFFECT, &effect);
    advance(800);
    CHECK(enabled && g_zcl_levelAttrs.curLevel == 50 && g_zcl_levelAttrs.remainingTime == 120);
    advance(6000);
    CHECK(enabled && g_zcl_levelAttrs.curLevel == 25);
    advance(6000);
    CHECK(!enabled && g_zcl_levelAttrs.curLevel == 100);
    sampleLight_onOffCb(&from, ZCL_CMD_ON_WITH_RECALL_GLOBAL_SCENE, NULL);
    effect.effectId = 1;
    effect.effectVariant = 0;
    sampleLight_onOffCb(&from, ZCL_CMD_OFF_WITH_EFFECT, &effect);
    advance(500);
    CHECK(enabled && g_zcl_levelAttrs.curLevel == 120);
    advance(1000);
    CHECK(!enabled && g_zcl_levelAttrs.curLevel == 100);
    command(254, 0, 1);
    sampleLight_onOffCb(&from, ZCL_CMD_OFF_WITH_EFFECT, &effect);
    advance(400);
    CHECK(enabled && g_zcl_levelAttrs.curLevel == 254);
    advance(1500);
    CHECK(!enabled && g_zcl_levelAttrs.curLevel == 254);
    command(111, 0, 1);
    sampleLight_onOffCb(&from, ZCL_CMD_OFF_WITH_EFFECT, &effect);
    advance(250);
    command(30, 0, 1);
    advance(2000);
    CHECK(enabled && g_zcl_levelAttrs.curLevel == 30);
    effect.effectId = 99;
    CHECK(sampleLight_onOffCb(&from, ZCL_CMD_OFF_WITH_EFFECT, &effect) == ZCL_STA_INVALID_VALUE && enabled);
    preset = 178;
    sampleLight_onOffCb(&from, ZCL_CMD_ONOFF_OFF, NULL);
    zcl_sceneEntry_t scene = {.transTime=1, .extFieldLen=8,
        .extField={6,0,1,1, 8,0,1,5}};
    peak_enabled_duty = 0;
    sampleLight_sceneRecallReqHandler(&from, &scene);
    CHECK(enabled && duty == 0);
    advance(500);
    CHECK(duty < c01z_light_compare(5,48000));
    advance(500);
    CHECK(g_zcl_levelAttrs.curLevel == 5 && peak_enabled_duty <= c01z_light_compare(5,48000));
    zcl_sceneEntry_t stored = {0};
    sampleLight_sceneStoreReqHandler(&stored);
    CHECK(stored.extFieldLen == 8);
    command(111, 0, 1);
    sampleLight_sceneRecallReqHandler(&from, &stored);
    CHECK(enabled && g_zcl_levelAttrs.curLevel == 5);
    u8 reversed[] = {8,0,1,2, 6,0,1,0};
    memcpy(stored.extField,reversed,sizeof(reversed));
    sampleLight_sceneRecallReqHandler(&from, &stored);
    CHECK(!enabled && g_zcl_levelAttrs.curLevel == 2);
    stored.extFieldLen = 7; /* a truncated second field must not partially apply the first */
    stored.extField[3] = 25;
    sampleLight_sceneRecallReqHandler(&from, &stored);
    CHECK(!enabled && g_zcl_levelAttrs.curLevel == 2);
    command(111, 0, 1);
    move_t move = {.moveMode=LEVEL_MOVE_DOWN, .rate=60};
    sampleLight_moveProcess(ZCL_CMD_LEVEL_MOVE, &move);
    sampleLight_levelTimerEvtCb(NULL);
    CHECK(g_zcl_levelAttrs.curLevel < 111);
    sampleLight_cancelLevelChange();
    u8 stopped = g_zcl_levelAttrs.curLevel;
    sampleLight_levelTimerEvtCb(NULL);
    CHECK(g_zcl_levelAttrs.curLevel == stopped);
    step_t step = {.stepMode=0, .stepSize=200, .transitionTime=0};
    sampleLight_stepProcess(ZCL_CMD_LEVEL_STEP, &step);
    CHECK(g_zcl_levelAttrs.curLevel == 254);
    sampleLight_onOffCb(&from, ZCL_CMD_ONOFF_OFF, NULL);
    unsigned before_level_command = countdown_cancels;
    moveToLvl_t turn_on = {.level=32, .transitionTime=0};
    sampleLight_levelCb(&from, ZCL_CMD_LEVEL_MOVE_TO_LEVEL_WITH_ON_OFF, &turn_on);
    CHECK(enabled && countdown_cancels == before_level_command + 1);
    sampleLight_onOffCb(&from, ZCL_CMD_ONOFF_OFF, NULL);
    before_level_command = countdown_cancels;
    move_t move_on = {.moveMode=0, .rate=60};
    sampleLight_levelCb(&from, ZCL_CMD_LEVEL_MOVE_WITH_ON_OFF, &move_on);
    CHECK(countdown_cancels == before_level_command);
    sampleLight_cancelLevelChange();
    puts("Verified fade restore, repeated Off, global scene, dim scene, Move, Step and Stop.");
#endif
    puts("700 ms: 140 increasing PWM steps and 140 decreasing steps; reversals, stop, off, low levels, long delays and clock wrap verified.");
}
