#pragma once
#include <stdint.h>

#define REC_A 0x10000u
#define REC_B 0x68000u
#define REC_SPAN 0x58000u
#define REC_LIMIT (REC_SPAN - 0x1000u)
#define REC_TICKET 0xd7000u
#define REC_MAGIC 0x31424143u
#define REC_CONFIRMED 0x444f4f47u
#define REC_ONCE 0x59415254u
#define REC_FACTORY_CRC 0xcbab9514u
#define REC_FACTORY_LEN 0x535e4u

/* Each descriptor is in the final sector of its own slot. The trial ticket
 * lives above the SDK's protected 768 KiB. All values are little-endian. */
struct rec_slot { uint32_t magic, base, generation, length, crc, confirmed; };
struct rec_ticket { uint32_t slot, generation, crc, once; };
enum rec_choice { REC_NONE, REC_STABLE, REC_TRIAL };

static inline int rec_usable(const struct rec_slot *s, uint32_t base) {
    return s->magic == REC_MAGIC && s->base == base && s->generation &&
           s->generation != UINT32_MAX && s->length >= 36 && s->length <= REC_LIMIT;
}

/* Caller supplies only descriptors whose image and link address were verified. */
static inline enum rec_choice rec_select(const struct rec_slot s[2], const struct rec_ticket *t, int *index) {
    int good = -1;
    for (int i = 0; i < 2; ++i) {
        if (rec_usable(&s[i], i ? REC_B : REC_A) && s[i].confirmed == REC_CONFIRMED &&
            (good < 0 || s[i].generation > s[good].generation)) good = i;
    }
    if (good < 0) return REC_NONE;
    int next = 1 - good;
    if (rec_usable(&s[next], next ? REC_B : REC_A) && s[next].confirmed == UINT32_MAX &&
        s[next].generation > s[good].generation && t->slot == s[next].base &&
        t->generation == s[next].generation && t->crc == s[next].crc && t->once == REC_ONCE) {
        *index = next;
        return REC_TRIAL;
    }
    *index = good;
    return REC_STABLE;
}
