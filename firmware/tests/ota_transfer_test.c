/* Native transport test. Compile against the actual patched SDK receiver. */
#include "ota.c"
#include "c01z_ota.c"

extern long read(int fd, void *data, unsigned long len);
extern void abort(void);
static u8 memory[0x100000];
static u8 original[sizeof(memory)];
static u8 packet[C01Z_APP_CAPACITY + C01Z_OTA_OVERHEAD];
static u8 ieee[8] = {7,6,5,4,3,2,1,2};
static ota_updateInfo_t info;
static bool locked;
static u32 fail_address;
#define CHECK(x) do { if (!(x)) return __LINE__; } while (0)

buf_sts_t ev_buf_free(u8 *p) { (void)p; return 0; }
void zb_getLocalExtAddr(addrExt_t dst) { memcpy(dst, ieee, 8); }
void flash_unlock(void) { locked = FALSE; }
void flash_lock(void) { locked = TRUE; }
void flash_read(u32 addr, u32 size, u8 *buf)
{
    if (addr > sizeof(memory) || size > sizeof(memory) - addr) abort();
    memcpy(buf, memory + addr, size);
}
void flash_erase(u32 addr)
{
    if (locked || (addr != C01Z_BOOT_RECORD && (addr < C01Z_OTA_STAGE ||
        addr >= C01Z_OTA_STAGE + C01Z_APP_CAPACITY || addr % 4096))) abort();
    memset(memory + addr, 0xff, 4096);
}
bool flash_writeWithCheck(u32 addr, u32 size, u8 *buf)
{
    if (locked || !((addr >= C01Z_OTA_STAGE && addr + size <= C01Z_OTA_STAGE + C01Z_APP_CAPACITY) ||
                    (addr >= C01Z_BOOT_RECORD && addr + size <= C01Z_BOOT_RECORD + 12))) abort();
    if (addr == fail_address) return FALSE;
    for (u32 i = 0; i < size; ++i) {
        memory[addr + i] &= buf[i];
        if (memory[addr + i] != buf[i]) return FALSE;
    }
    return TRUE;
}
unsigned int xcrc32(const unsigned char *buf, int size, unsigned int crc)
{
    while (size--) {
        crc ^= *buf++;
        for (int i = 0; i < 8; i++)
            crc = (crc >> 1) ^ ((crc & 1) ? 0xedb88320u : 0);
    }
    return crc;
}
static int receive(u32 size, u8 chunk, u32 limit)
{
    u32 offset = 0;
    memset(&info, 0, sizeof(info));
    memset(&otaClientInfo, 0, sizeof(otaClientInfo));
    pOtaUpdateInfo = &info;
    otaClientInfo.clientOtaFlg = OTA_FLAG_IMAGE_MAGIC_0;
    otaClientInfo.crcValue = 0xffffffff;
    zcl_attr_downloadFileVer = le32(packet + 14);
    zcl_attr_imageUpgradeStatus = IMAGE_UPGRADE_STATUS_DOWNLOAD_IN_PROGRESS;
    zcl_attr_fileOffset = 0;
    g_otaCtx.downloadImageSize = size;
    locked = TRUE;
    while (offset < limit) {
        u8 n = limit - offset < chunk ? limit - offset : chunk;
        int status = ota_imageDataProcess(n, packet + offset);
        if (status != ZCL_STA_SUCCESS) return status;
        offset += n;
        if (zcl_attr_fileOffset != offset) abort();
    }
    locked = TRUE;  /* SDK re-locks before the completion callback. */
    return 0;
}

int main(void)
{
    u32 size = 0;
    long n;
    for (u32 i = 0; i < sizeof(original); ++i) original[i] = (u8)(i + (i >> 12));
    memset(original + C01Z_BOOT_RECORD, 0xff, 4096);
    memcpy(memory, original, sizeof(memory));
    while ((n = read(0, packet + size, sizeof(packet) - size)) > 0) size += n;
    CHECK(size > C01Z_OTA_OVERHEAD + 100);
    u32 app_size = size - C01Z_OTA_OVERHEAD;
    u32 version = le32(packet + 14);
    u32 erased_size = (app_size + 4095) & ~4095u;
    CHECK(receive(size, 37, size / 2) == 0);
    CHECK(!c01z_ota_prepare(version, app_size));
    CHECK(le32(memory + C01Z_BOOT_RECORD) == 0xffffffff);
    memory[C01Z_OTA_STAGE] = 0x11;
    packet[56] ^= 1;
    CHECK(receive(size, 17, size) == ZCL_STA_INVALID_IMAGE);
    CHECK(locked && memory[C01Z_OTA_STAGE] == 0x11);
    packet[56] ^= 1;
    packet[size - 1] ^= 1;
    CHECK(receive(size, 48, size) == ZCL_STA_INVALID_IMAGE);
    packet[size - 1] ^= 1;
    for (u8 block = 1; block <= 64; block += 9) {
        CHECK(receive(size, block, size) == 0);
        CHECK(zcl_attr_imageUpgradeStatus == IMAGE_UPGRADE_STATUS_DOWNLOAD_COMPLETE);
        CHECK(memory[C01Z_OTA_STAGE + 8] == 0xff);
    }
    fail_address = C01Z_BOOT_RECORD + 8;
    CHECK(!c01z_ota_prepare(version, app_size));
    CHECK(locked && le32(memory + C01Z_BOOT_RECORD + 8) != 1);
    fail_address = 0;
    CHECK(receive(size, 50, size) == 0);
    CHECK(c01z_ota_prepare(version, app_size));
    CHECK(!locked);
    CHECK(le32(memory + C01Z_BOOT_RECORD) == C01Z_OTA_STAGE + 1);
    CHECK(le32(memory + C01Z_BOOT_RECORD + 4) == C01Z_OTA_STAGE);
    CHECK(le32(memory + C01Z_BOOT_RECORD + 8) == 1);
    CHECK(memcmp(memory + C01Z_OTA_STAGE, packet + C01Z_OTA_OVERHEAD, app_size) == 0);
    CHECK(memcmp(memory, original, C01Z_OTA_STAGE) == 0);
    u32 slot_end = C01Z_OTA_STAGE + erased_size;
    CHECK(memcmp(memory + slot_end, original + slot_end, C01Z_BOOT_RECORD - slot_end) == 0);
    CHECK(memcmp(memory + C01Z_BOOT_RECORD + 4096, original + C01Z_BOOT_RECORD + 4096,
                 sizeof(memory) - C01Z_BOOT_RECORD - 4096) == 0);
    /* Model the original loader's sector erase and 256-byte page copies in RAM. */
    memset(memory + 0x8000, 0xff, erased_size);
    u32 source = le32(memory + C01Z_BOOT_RECORD + 4);
    u32 copied = (le32(memory + source + 24) + 255) & ~255u;
    CHECK(copied <= erased_size);
    for (u32 pos = 0; pos < copied; pos += 256)
        memcpy(memory + 0x8000 + pos, memory + source + pos, 256);
    CHECK(memcmp(memory + 0x8000, packet + C01Z_OTA_OVERHEAD, app_size) == 0);
    CHECK(memcmp(memory, original, 0x8000) == 0);
    return 0;
}
