#pragma once

/* Both addresses are physical. The OEM bootloader reads the source address from its record. */
#ifdef C01Z_SLOT
#include "trial.h"
#define C01Z_OTA_STAGE REC_PEER
#define C01Z_APP_CAPACITY REC_LIMIT
#else
#define C01Z_OTA_STAGE        0x60000u
#define C01Z_APP_CAPACITY     0x54000u
#endif
#define C01Z_OTA_HEADER_SIZE  68u
#define C01Z_OTA_OVERHEAD     (C01Z_OTA_HEADER_SIZE + 6u)
#define C01Z_BOOT_RECORD      0xf7000u

bool c01z_ota_header_ok(const u8 *header, const u8 *ieee, u32 version, u32 total);
bool c01z_ota_prepare(u32 version, u32 image_size);
