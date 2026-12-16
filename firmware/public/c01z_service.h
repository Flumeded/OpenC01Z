#pragma once
#include "zcl_include.h"

/* Packed ZCL octet string. Multibyte fields are little endian on TC32. */
typedef struct _attribute_packed_ {
    u8 length, format, cause, status, command_cluster, command, transaction, enabled;
    u16 compare, period, parent;
    u32 last_reply_ms, incident_ms;
    u8 recovered, recovery_status;
} c01z_incident_t;
extern c01z_incident_t c01z_incident;
extern u8 c01z_daily_enabled;
extern u32 c01z_countdown_seconds;
u8 c01z_countdown_set(const u8 *data, u16 length);
void c01z_countdown_cancel(void);
void c01z_service_load(void);
u8 c01z_daily_set(const u8 *data, u16 length);
u8 c01z_plain_on_level(void);
void c01z_time_response(zclIncoming_t *msg);
void c01z_service_poll(u32 now);
void c01z_service_command(u8 cluster, u8 command, u8 transaction);
void c01z_service_failure(u8 cause, u8 status);
void c01z_service_reply(bool repaired);
enum { INCIDENT_REFUSAL = 1, INCIDENT_TIMEOUT, INCIDENT_REPORT, INCIDENT_APS };
void c01z_service_rejoin_status(u8 status);
