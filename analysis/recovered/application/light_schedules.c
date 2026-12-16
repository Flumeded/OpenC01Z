/* Factory 101 callbacks registered for individual wake and dim schedule rows. */
#include <stdint.h>

struct dim_table {
    uint8_t header[2];
    uint8_t rows[4][11];
};

struct wake_table {
    uint8_t header[2];
    uint8_t rows[4][12];
};

extern struct dim_table dim_schedule;
extern struct wake_table wake_schedule;
extern void read_light_onoff_state(uint8_t *on);
extern void cancel_scheduled_dim_ramp(void);
extern void cancel_scheduled_wake_hold_and_ramp(void);
extern void cancel_scheduled_wake_hold(void);
extern void start_dim_schedule_row(unsigned row);
extern void start_wake_schedule_row(unsigned row);

static inline void try_dim(unsigned row)
{
    uint8_t on;
    read_light_onoff_state(&on);
    if (dim_schedule.rows[row][0] && on == 1) {
        cancel_scheduled_dim_ramp();
        cancel_scheduled_wake_hold_and_ramp();
        cancel_scheduled_wake_hold();
        start_dim_schedule_row(row);
    }
}

static inline void try_wake(unsigned row)
{
    uint8_t on;
    read_light_onoff_state(&on);
    if (wake_schedule.rows[row][0] && on == 0) {
        cancel_scheduled_dim_ramp();
        cancel_scheduled_wake_hold_and_ramp();
        cancel_scheduled_wake_hold();
        start_wake_schedule_row(row);
    }
}

void wake_row_3(void) { try_wake(3); }
void wake_row_2(void) { try_wake(2); }
void wake_row_1(void) { try_wake(1); }
void wake_row_0(void) { try_wake(0); }
void dim_row_3(void) { try_dim(3); }
void dim_row_2(void) { try_dim(2); }
void dim_row_1(void) { try_dim(1); }
void dim_row_0(void) { try_dim(0); }
