#pragma once
#include "slots.h"
#define REC_PEER (C01Z_SLOT == REC_A ? REC_B : REC_A)
#define REC_IMAGE_TYPE(base) ((base) == REC_A ? 0xca01u : 0xca02u)
int trial_is_confirmed(void);
void trial_network_ready(int fresh);
void trial_poll(void);
int trial_confirm(void);
int trial_arm(uint32_t size, uint32_t crc);
