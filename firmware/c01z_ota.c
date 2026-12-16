#include "tl_common.h"
#include "zb_api.h"
#include "zcl_include.h"
#include "ota.h"
#include "c01z_ota.h"

static u32 le32(const u8 *p)
{
    return p[0] | ((u32)p[1] << 8) | ((u32)p[2] << 16) | ((u32)p[3] << 24);
}

static u16 le16(const u8 *p)
{
    return p[0] | ((u16)p[1] << 8);
}

bool c01z_ota_header_ok(const u8 *h, const u8 *ieee, u32 version, u32 total)
{
    /* Packed optional fields: destination EUI64, minimum HW, maximum HW. */
#ifdef C01Z_SLOT
    const u16 image_type = REC_IMAGE_TYPE(REC_PEER);
#else
    const u16 image_type = 0xd3a3;
#endif
    return le32(h) == 0x0beef11e && le16(h + 4) == 0x0100 &&
           le16(h + 6) == C01Z_OTA_HEADER_SIZE && le16(h + 8) == 6 &&
           le16(h + 10) == 0x1141 && le16(h + 12) == image_type &&
           le32(h + 14) == version && le16(h + 18) == 2 && le32(h + 52) == total &&
           !memcmp(h + 56, ieee, 8) && le16(h + 64) <= C01Z_HARDWARE_VERSION &&
           le16(h + 66) >= C01Z_HARDWARE_VERSION;
}

bool c01z_ota_prepare(u32 version, u32 image_size)
{
    u8 hdr[32];
    u8 stored_crc[4];
    u8 marker = 0x4b;
#ifndef C01Z_SLOT
    u32 record[3] = {C01Z_OTA_STAGE + 1, C01Z_OTA_STAGE, 1};
#endif
    if (image_size < sizeof(hdr) + 4 || image_size > C01Z_APP_CAPACITY)
        return FALSE;
    flash_read(C01Z_OTA_STAGE, sizeof(hdr), hdr);
    flash_read(C01Z_OTA_STAGE + image_size - 4, 4, stored_crc);
    if (le32(hdr + 24) != image_size || le16(hdr + 6) != 0x025d ||
        le32(hdr + 8) != 0x544c4eff || le16(hdr + 14) != 0x88 ||
        !le16(hdr + 12) || le16(hdr + 12) > 0x500)
        return FALSE;
#ifdef C01Z_SLOT
    if (!trial_is_confirmed() || le32(hdr + 28) != REC_PEER || le16(hdr + 12) > 0x300 ||
        le32(hdr + 2) != version || le16(hdr + 18) != 0x1141 ||
        le16(hdr + 20) != REC_IMAGE_TYPE(REC_PEER)) return FALSE;
#else
    if (version == 101) {
        /* The stock application has no embedded Zigbee identity fields. */
        if (image_size != 0x535e4 || le32(stored_crc) != 0xcbab9514)
            return FALSE;
    } else if (le32(hdr + 2) != version || le16(hdr + 18) != 0x1141 ||
               le16(hdr + 20) != 0xd3a3) {
        return FALSE;
    }
#endif
    if (!ota_newImageValid(C01Z_OTA_STAGE))
        return FALSE;
    flash_unlock();
    if (flash_writeWithCheck(C01Z_OTA_STAGE + 8, 1, &marker)) {
#ifdef C01Z_SLOT
        bool ok = trial_arm(image_size, le32(stored_crc));
        flash_lock();
        return ok;
#else
        flash_erase(C01Z_BOOT_RECORD);
        u32 erased[3];
        flash_read(C01Z_BOOT_RECORD, sizeof(erased), (u8 *)erased);
        if (erased[0] == 0xffffffff && erased[1] == 0xffffffff && erased[2] == 0xffffffff &&
            flash_writeWithCheck(C01Z_BOOT_RECORD, 8, (u8 *)record) &&
            flash_writeWithCheck(C01Z_BOOT_RECORD + 8, 4, (u8 *)&record[2]))
            return TRUE; /* Loader copies the verified slot; next app initializes protection. */
#endif
    }
    flash_lock();
    return FALSE;
}
