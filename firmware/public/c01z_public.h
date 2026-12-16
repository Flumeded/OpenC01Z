#pragma once

#ifdef C01Z_PARENT_TRACE
typedef struct {
    u8 length, outcome, coordinator_beacons, rejected_short, rejected_other;
    u8 last_lqi, last_flags, last_insert_status;
    u8 rejoin_requests, request_status, confirmations, confirm_status, direct_probes;
#ifdef C01Z_DIRECT_LQI
    u8 minimum_lqi, maximum_lqi, below_threshold;
#endif
} c01z_parent_trace_t;
extern c01z_parent_trace_t c01z_parent_trace;
void c01z_trace_rejoin_request(u8 status);
void c01z_trace_rejoin_confirm(u8 status);
#endif

#ifdef C01Z_PARENT_POLICY
extern u8 c01z_coordinator_only;
bool c01z_parent_mismatch(void);
#ifdef C01Z_LINK_RECOVERY
void c01z_parent_trial_poll(u32 now);
bool c01z_parent_trial_direct(void);
void c01z_parent_trial_confirm(void);
#endif
#endif

extern u8 c01z_floor;     /* tenths of a percent at level 1 */
extern u16 c01z_pwm_hz;
void c01z_light_settings_load(void);
u8 c01z_light_setting_write(u8 command, const u8 *data, u16 length);
u16 c01z_light_compare(u8 level, u16 period);
void c01z_refresh_level(void);
void c01z_diag_poll(void);
void c01z_fade_to(u8 target, u16 tenths, bool with_onoff);
void c01z_fade_poll(void);
void c01z_fade_two_stage_off(bool dim_up);
u8 c01z_fade_switch_level(void);
void c01z_fade_stop(void);
