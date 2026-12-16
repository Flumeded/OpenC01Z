#include "tl_common.h"
#include "zb_api.h"
#include "zcl_include.h"

static u16 cmp[6], period[6];
static u8 enable_mask;
#undef reg_pwm_cmp
#undef reg_pwm_max
#undef reg_pwm_enable
#define reg_pwm_cmp(id) cmp[id]
#define reg_pwm_max(id) period[id]
#define reg_pwm_enable enable_mask
#define C01Z_DIAG_GPIO_TEST 1
static u8 inputs[4], enabled[4];
static u32 now;
static void enable_input(u16 pin, unsigned value) { if (value) enabled[pin >> 8] |= (u8)pin; }
static void sample_inputs(u8 *out) { memcpy(out, inputs, sizeof(inputs)); }
#undef clock_time
#undef clock_time_exceed
#define clock_time() now
#define clock_time_exceed(t,us) ((u32)(now - (t)) > (us))
#define gpio_set_input_en enable_input
#define gpio_read_all sample_inputs
#include "../c01z_diag.c"
#ifdef C01Z_PUBLIC
u8 c01z_floor = 4;
u16 c01z_pwm_hz = 500;
u8 c01z_light_setting_write(u8 cmd, const u8 *data, u16 len)
{
    return cmd == 2 && len == 1 && data[0] == 4 ? ZCL_STA_SUCCESS : ZCL_STA_INVALID_VALUE;
}
#endif
static void sample(void) { now += 10001; c01z_diag_gpio_poll(); }

#define CHECK(cond) do { if (!(cond)) return __LINE__; } while (0)
// Telink implements these foundation handlers in zcl.c without public prototypes.
zclAttrInfo_t *zcl_attrRead(u8 ep, u16 cluster, u16 id, status_t *status);
status_t zcl_attrWrite(u8 ep, u16 cluster, zclWriteRec_t *request, bool apply);

int main(void)
{
    CHECK(c01z_diag_register(1, MANUFACTURER_CODE_NONE, C01Z_DIAG_ATTR_COUNT, c01z_diag_attrs, NULL) == ZCL_STA_SUCCESS);
    clusterInfo_t *cluster = zcl_findCluster(1, C01Z_DIAG_CLUSTER);
    CHECK(cluster && cluster->cmdHandlerFunc(NULL) == ZCL_STA_UNSUP_CLUSTER_COMMAND);
    for (unsigned i = 0; i < C01Z_DIAG_ATTR_COUNT; i++) {
        const zclAttrInfo_t *attr = &c01z_diag_attrs[i];
        status_t status;
        CHECK(zcl_attrRead(1, C01Z_DIAG_CLUSTER, attr->id, &status) == attr);
        CHECK(status == ZCL_STA_SUCCESS);
        zclWriteRec_t write = {attr->id, attr->type, NULL};
        CHECK(zcl_attrWrite(1, C01Z_DIAG_CLUSTER, &write, TRUE) == ZCL_STA_READ_ONLY);
    }
    CHECK(history[0] == 0 && commands == 0);
    c01z_diag_command(6, 1, 254);
    CHECK(commands == 1 && history[0] == 4 && history[4] == 254);
    cmp[4] = 24000;
    period[4] = 48000;
    enable_mask = BIT(4);
    c01z_diag_pwm();
    CHECK(compare_ticks == 24000 && period_ticks == 48000 && output_enabled && pwm_updates == 1);
    enable_mask = BIT(3);
    c01z_diag_pwm();
    CHECK(!output_enabled && pwm_updates == 2);
    c01z_diag_report(6, ZCL_STA_SUCCESS);
    c01z_diag_report(8, ZCL_STA_INSUFFICIENT_SPACE);
    c01z_diag_report(C01Z_DIAG_CLUSTER, ZCL_STA_SUCCESS);
    CHECK(reports_ok == 1 && reports_failed == 1);
    apsdeDataConf_t tx = {0};
    tx.clusterId = 6;
    tx.status = APS_STATUS_SUCCESS;
    c01z_diag_confirm(&tx);
    tx.status = 0xa7;
    c01z_diag_confirm(&tx);
    tx.clusterId = C01Z_DIAG_CLUSTER;
    c01z_diag_confirm(&tx);
    CHECK(aps_ok == 1 && aps_failed == 1);
    c01z_diag_network(0x11);
#ifdef C01Z_PUBLIC
    CHECK(history[0] == 28 && history[25] == 4 && history[27] == 0x11);
#else
    CHECK(history[0] == 24 && history[21] == 4 && history[23] == 0x11);
#endif
    for (u8 i = 0; i < 10; i++) c01z_diag_command(8, 0, i);
    CHECK(history[0] == 32 && commands == 11);
    for (u8 i = 0; i < 8; i++) {
        CHECK(history[1 + 4*i] == 1 && history[2 + 4*i] == 8 && history[4 + 4*i] == i + 2);
    }
    u16 length;
    u8 value[1 + HISTORY_BYTES];
    CHECK(zcl_getAttrVal(1, C01Z_DIAG_CLUSTER, 8, &length, value) == ZCL_STA_SUCCESS);
    CHECK(length == 33 && value[0] == 32 && value[32] == 9);
    memset(inputs, 0xff, sizeof(inputs));
    sample(); sample();
    CHECK(enabled[0] == 0x03 && enabled[1] == 0xe2 && enabled[2] == 0x1f && enabled[3] == 0x9c);
    CHECK(gpio_status[1] == 0x80 && gpio_status[4] == 0 && gpio_status[11] == 0 && gpio_status[18] == 0);
    inputs[3] &= ~BIT(3); sample(); sample();
    inputs[3] |= BIT(3); sample(); /* chatter */
    CHECK(gpio_status[1] == 0x80);
    inputs[3] &= ~BIT(3); sample(); sample(); sample(); sample();
    CHECK(gpio_status[1] == 1 && history[29] == 5 && history[30] == 1 && history[31] == 0);
    inputs[3] |= BIT(3); sample(); sample(); sample();
    CHECK(gpio_status[1] == 0x82 && history[31] == 1 && history[32] == 2);
    CHECK(zcl_getAttrVal(1, C01Z_DIAG_CLUSTER, 10, &length, value) == ZCL_STA_SUCCESS);
    CHECK(length == 21 && value[0] == 20 && value[1] == 0x82);
#ifdef C01Z_PUBLIC
    zclIncoming_t msg = {0};
    msg.addrInfo.dstEp = 1;
    msg.hdr.cmd = 2;
    msg.dataLen = 1;
    msg.pData = &c01z_floor;
    CHECK(cluster->cmdHandlerFunc(&msg) == ZCL_STA_SUCCESS);
    msg.addrInfo.srcAddr = 1;
    CHECK(cluster->cmdHandlerFunc(&msg) == ZCL_STA_UNSUP_CLUSTER_COMMAND);
    now = 0xffffff00u;
    c01z_diag_poll();
    u32 before = millis;
    now += SYSTEM_TIMER_TICK_1MS * 100;
    c01z_diag_commissioning(0x12);
    CHECK(timeline[0] == 48 && timeline[45] == 9 && timeline[47] == 0x12);
    u32 logged;
    memcpy(&logged, timeline + 41, sizeof(logged));
    CHECK(logged == before + 100);
#endif
    return 0;
}
