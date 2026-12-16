#pragma once

#include "zb_api.h"

enum {
    LINK_TIMEOUT = 1, LINK_LOCAL_FAILURE, LINK_ROUTE_DISCOVERY, LINK_SECURE_REJOIN,
    LINK_VERIFIED
};
void c01z_link_poll(u32 now_ms);
void c01z_link_hint(void);
#ifdef C01Z_PARENT_POLICY
void c01z_link_begin_parent_trial(void);
#endif
void c01z_link_response(const zdo_zdpDataInd_t *ind);
void c01z_diag_link(u8 event, u8 detail, u8 seq);
bool c01z_rejoin_timer_active(void);
