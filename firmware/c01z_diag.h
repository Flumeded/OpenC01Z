#pragma once
#include "zcl_include.h"

#define C01Z_DIAG_CLUSTER 0xFC10
#if defined(C01Z_PUBLIC) || defined(C01Z_SLOT) || defined(C01Z_DIAG_GPIO_TEST)
#define C01Z_GPIO_LOG 1
#ifdef C01Z_PUBLIC
#if defined(C01Z_DIRECT_LQI)
#define C01Z_DIAG_ATTR_COUNT 21
u32 c01z_millis(void);
#elif defined(C01Z_PARENT_TRACE)
#define C01Z_DIAG_ATTR_COUNT 18
#elif defined(C01Z_PARENT_POLICY)
#define C01Z_DIAG_ATTR_COUNT 17
#else
#define C01Z_DIAG_ATTR_COUNT 15
#endif
void c01z_diag_commissioning(u8 status);
#else
#define C01Z_DIAG_ATTR_COUNT 12
#endif
void c01z_diag_gpio_poll(void);
void c01z_diag_boot(u8 count);
#else
#define C01Z_DIAG_ATTR_COUNT 11
#endif
extern const zclAttrInfo_t c01z_diag_attrs[C01Z_DIAG_ATTR_COUNT];

status_t c01z_diag_register(u8 ep, u16 manufacturer, u8 count,
                            const zclAttrInfo_t attrs[], cluster_forAppCb_t cb);
void c01z_diag_command(u8 cluster, u8 command, u8 transaction);
void c01z_diag_pwm(void);
void c01z_diag_report(u16 cluster, u8 status);
void c01z_diag_confirm(void *arg);
void c01z_diag_network(u8 status);
