#include "tl_common.h"
#include "c01z_counter.h"

/* SDK helpers from drv_nv.c. The sector index is needed for an atomic journal rollover. */
extern nv_sts_t nv_sector_read(bool writing, u16 id, u8 count, nv_sect_info_t *info);
extern nv_sts_t nv_nwkFrameCountSearch(u8 id, u8 sector, u32 *last, u32 *end);
extern nv_sts_t nv_nwkFrameCountSaveToFlashHandler(bool rotate, u8 *sector, u32 value);

enum { OEM_COUNTER_BASE = 0xe0000, COUNTER_STEP = 1024 };

static bool factory_checkpoint(u32 *highest)
{
    bool found = FALSE;
    for (u8 sector = 0; sector < 2; ++sector) {
        u32 base = OEM_COUNTER_BASE + sector * FLASH_SECTOR_SIZE;
        nv_sect_info_t header;
        flash_read(base, sizeof(header), (u8 *)&header);
        if (header.usedFlag != NV_SECTOR_VALID)
            continue;
        if (header.idName != NV_MODULE_NWK_FRAME_COUNT || header.opSect != sector)
            return FALSE;

        u32 previous = 0;
        bool ended = FALSE;
        bool have_word = FALSE;
        for (u32 pos = 0; pos < FLASH_SECTOR_SIZE; pos += 64) {
            u32 words[16];
            flash_read(base + pos, sizeof(words), (u8 *)words);
            for (unsigned i = pos == 0 ? 1 : 0; i < 16; ++i) {
                u32 word = words[i];
                if (word == 0xffffffff) {
                    ended = TRUE;
                    continue;
                }
                if (ended || (have_word && word < previous))
                    return FALSE;
                have_word = TRUE;
                previous = word;
            }
        }
        if (!have_word)
            return FALSE;
        if (!found || previous > *highest)
            *highest = previous;
        found = TRUE;
    }
    return found;
}

/* Run before BDB can send anything. Store in development NV only. */
u32 c01z_reserve_counter(void)
{
    u32 factory = 0, last = 0, end = 0;
    if (!factory_checkpoint(&factory))
        return 0;

    nv_sect_info_t header;
    nv_sts_t status = nv_sector_read(FALSE, NV_MODULE_NWK_FRAME_COUNT, 2, &header);
    u8 sector = 0;
    bool existing = status == NV_SUCC;
    if (existing) {
        sector = header.opSect & 1;
        if (nv_nwkFrameCountSearch(NV_MODULE_NWK_FRAME_COUNT, sector, &last, &end) != NV_SUCC)
            return 0;
    } else if (status == NV_ITEM_NOT_FOUND) {
        /* Only a blank journal or an interrupted very first SDK append is recoverable here.
         * Never erase an unrecognised journal that might include an issued counter. */
        for (unsigned n = 0; n < 2; ++n) {
            u32 words[16];
            for (u32 pos = 0; pos < FLASH_SECTOR_SIZE; pos += sizeof(words)) {
                flash_read(MODULE_SECT_START(NV_MODULE_NWK_FRAME_COUNT, n) + pos,
                           sizeof(words), (u8 *)words);
                for (unsigned i = 0; i < 16; ++i) {
                    if (words[i] == 0xffffffff) continue;
                    if (n == 0 && pos == 0 && i == 1 && words[0] == 0xffffffff) {
                        if (words[i] > last) last = words[i];
                    } else {
                        return 0;
                    }
                }
            }
        }
    } else {
        return 0;
    }
    u32 high = last > factory ? last : factory;
    /* Leave room for the SDK's additional cold-boot stride and avoid the erased sentinel. */
    if (high >= 0xffffffffu - 3 * COUNTER_STEP)
        return 0;
    /* A last OEM checkpoint can precede an already transmitted boundary frame. */
    u32 start = high + (factory >= last ? 2 * COUNTER_STEP : COUNTER_STEP);
    /* A jump larger than the normal stride must start a new sector: the SDK checks
     * adjacent checkpoints on recovery and can reject a large delta in one sector. */
    bool rotate = existing && factory > last;
    if (nv_nwkFrameCountSaveToFlashHandler(rotate, &sector, start) != NV_SUCC)
        return 0;
    u32 saved = 0;
    if (nv_nwkFrameCountFromFlash(&saved) != NV_SUCC || saved != start)
        return 0;
    return start;
}
