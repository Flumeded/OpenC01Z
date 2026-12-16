/* Reconstructed from the factory effect-sync callbacks and countdown reporter. */
#include <stdint.h>

extern uint8_t effect_sync_active, effect_sync_pending;
extern void arm_light_timer(unsigned slot, unsigned milliseconds, void (*callback)(void));
extern void jump_to_effect_row(unsigned row);
extern void apply_stored_light_state(void);

void arm_periodic_effect_step_sync(void)
{
    effect_sync_active = 1;
    effect_sync_pending = 1;
    arm_light_timer(11, 30000, arm_periodic_effect_step_sync);
}

void handle_effect_step_send_result(uint8_t status, const uint8_t *frame)
{
    if (status == 6 || status == 0) {
        jump_to_effect_row(frame[31]);
    } else if (status != 4) {
        effect_sync_pending = 1;
    }
}

void apply_light_state_timer(void)
{
    apply_stored_light_state();
}

/* Only the fields assigned by this reporter have names. */
struct countdown_report {
    uint16_t delay;
    uint8_t reserved_02[2];
    uint8_t tag, command, reserved_06[5], field_0b, mode, reserved_0d[7];
    uint8_t field_14, reserved_15;
    uint16_t cluster;
    uint8_t reserved_18[4], field_1c, reserved_1d[3];
    uint16_t attribute;
    uint8_t type, length, value[4], reserved_28[88];
};

extern void *factory_memset(void *destination, int value, unsigned size);
extern void filter_application_send_queues(unsigned operation, const uint8_t *tag);
extern void enqueue_application_transmission(const void *descriptor, unsigned initial, unsigned interval);

void queue_countdown_attribute_report(unsigned mode, uint32_t delay, uint32_t seconds)
{
    struct countdown_report report;
    factory_memset(&report, 0, sizeof(report));
    if (delay >= 35000) return;
    report.delay = delay;
    report.mode = mode;
    report.tag = 0x6a;
    report.field_0b = 1;
    report.command = 10;
    report.cluster = 6;
    report.field_14 = 1;
    report.field_1c = 1;
    report.attribute = 0xf000;
    report.type = 0x23;
    report.length = 4;
    report.value[0] = seconds;
    report.value[1] = seconds >> 8;
    report.value[2] = seconds >> 16;
    report.value[3] = seconds >> 24;
    filter_application_send_queues(3, &report.tag);
    enqueue_application_transmission(&report, 0, 1000);
}
