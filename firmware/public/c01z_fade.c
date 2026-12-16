#include "tl_common.h"
#include "zb_api.h"
#include "zcl_include.h"
#include "sampleLight.h"
#include "c01z_public.h"
#include "c01z_diag.h"

/* Level Control durations are in tenths of a second. Keep both timing and
 * fractional brightness local; radio reporting still sees ordinary ZCL levels. */
static struct {
    u16 position, target, distance; /* Zigbee brightness in Q8 */
    u32 tick, duration_ms, left_ms, remainder, tail_ms;
    u8 return_level;
    bool switch_off;
} fade;

static void render(u16 position)
{
    u8 level = position >> 8;
    u8 fraction = position & 255;
    u16 period = C01Z_PWM_CLOCK_HZ / c01z_pwm_hz;
    u16 duty = c01z_light_compare(level, period);
    if (fraction) {
        u16 next = c01z_light_compare(level + 1, period);
        duty += ((u32)(next - duty) * fraction + 128) >> 8;
    }
    drv_pwm_cfg(COOL_LIGHT_PWM_CHANNEL, duty, period);
    c01z_diag_pwm();
}

static void publish_position(void)
{
    zcl_levelAttr_t *level = zcl_levelAttrGet();
    u8 rounded = (fade.position + 128u) >> 8;
    level->curLevel = rounded ? rounded : ZCL_LEVEL_ATTR_MIN_LEVEL;
    level->remainingTime = (fade.left_ms + fade.tail_ms + 99) / 100;
    render(fade.position);
    if (!fade.left_ms && fade.switch_off) {
        level->curLevel = fade.return_level;
        sampleLight_onOffUpdate(ZCL_CMD_ONOFF_OFF);
        render((u16)level->curLevel << 8);
    }
}

void c01z_fade_poll(void)
{
    if (!fade.left_ms) return;
    u32 elapsed = (u32)(clock_time() - fade.tick) / SYSTEM_TIMER_TICK_1MS;
    if (elapsed < 5 && elapsed < fade.left_ms) return;
    if (fade.tail_ms && elapsed >= fade.left_ms) {
        /* Consume the first segment, even if one delayed poll spans both. */
        elapsed -= fade.left_ms;
        fade.tick += fade.left_ms * SYSTEM_TIMER_TICK_1MS;
        fade.position = fade.target;
        fade.distance = fade.position;
        fade.target = 0;
        fade.left_ms = fade.duration_ms = fade.tail_ms;
        fade.tail_ms = fade.remainder = 0;
        fade.switch_off = TRUE;
    }
    if (elapsed >= fade.left_ms) {
        fade.left_ms = 0;
        fade.position = fade.target;
    } else {
        fade.tick += elapsed * SYSTEM_TIMER_TICK_1MS;
        fade.left_ms -= elapsed;
        /* Carry the fractional step across polls. Even after a long pause the
         * product plus remainder fits in 32 bits for the longest ZCL fade. */
        while (elapsed) {
            u32 chunk = elapsed > 60000 ? 60000 : elapsed;
            u32 numerator = fade.distance * chunk + fade.remainder;
            u16 advance = numerator / fade.duration_ms;
            fade.remainder = numerator % fade.duration_ms;
            if (fade.position < fade.target) fade.position += advance;
            else fade.position -= advance;
            elapsed -= chunk;
        }
    }
    publish_position();
}

u8 c01z_fade_switch_level(void)
{
    return fade.left_ms && (fade.switch_off || fade.tail_ms) ? fade.return_level : 0;
}

void c01z_fade_stop(void)
{
    fade.tail_ms = 0;
    if (fade.left_ms) {
        fade.left_ms = 0;
        g_zcl_levelAttrs.remainingTime = 0;
    }
}

void c01z_fade_to(u8 target, u16 tenths, bool with_onoff)
{
    c01z_fade_poll();
    bool on = g_zcl_onOffAttrs.onOff;
    u16 start = fade.left_ms ? fade.position : (u16)g_zcl_levelAttrs.curLevel << 8;
    /* Repeated Off during the same ramp retains its original restore level. */
    if (!(fade.left_ms && (fade.switch_off || fade.tail_ms) && with_onoff && !target))
        fade.return_level = g_zcl_levelAttrs.curLevel ? g_zcl_levelAttrs.curLevel : ZCL_LEVEL_ATTR_MIN_LEVEL;
    c01z_fade_stop();
    if (with_onoff && !on) start = 0;
    fade.switch_off = with_onoff && !target;
    if (!target && !with_onoff) target = ZCL_LEVEL_ATTR_MIN_LEVEL;
    if (target > ZCL_LEVEL_ATTR_MAX_LEVEL) target = ZCL_LEVEL_ATTR_MAX_LEVEL;
    fade.position = start;
    fade.target = (u16)target << 8;
    fade.distance = start > fade.target ? start - fade.target : fade.target - start;
    fade.duration_ms = tenths == 0xffff ? 0 : (u32)tenths * 100;
    if (with_onoff && target && !on) {
        render(0);
        sampleLight_onOffUpdate(ZCL_CMD_ONOFF_ON);
    }
    fade.left_ms = fade.distance ? fade.duration_ms : 0;
    fade.remainder = 0;
    fade.tick = clock_time();
    if (!fade.left_ms) fade.position = fade.target;
    publish_position();
}

void c01z_fade_two_stage_off(bool dim_up)
{
    u8 original = g_zcl_levelAttrs.curLevel;
    if (!g_zcl_onOffAttrs.onOff) {
        c01z_fade_to(0, 0, TRUE);
        return;
    }
    u16 middle = dim_up ? (original * 6u + 2) / 5 : (original + 1u) / 2;
    if (middle > ZCL_LEVEL_ATTR_MAX_LEVEL) middle = ZCL_LEVEL_ATTR_MAX_LEVEL;
    if (!middle) middle = ZCL_LEVEL_ATTR_MIN_LEVEL;
    u16 first = dim_up ? 5 : 8;
    c01z_fade_to(middle, first, FALSE);
    /* Keep the first segment's duration even when the output is at its limit. */
    fade.return_level = original ? original : ZCL_LEVEL_ATTR_MIN_LEVEL;
    fade.left_ms = first * 100;
    fade.tail_ms = dim_up ? 1000 : 12000;
    g_zcl_levelAttrs.remainingTime = (fade.left_ms + fade.tail_ms) / 100;
}
