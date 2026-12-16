/* Exercise the vendor scene-table operations with a simulated persistence layer. */
#include "tl_common.h"
#include "zb_api.h"
#include "zcl_include.h"
#include "sampleLight.h"

extern int puts(const char *);
extern void exit(int);
extern void zcl_scene_sceneTabClear(void);
extern nv_sts_t zcl_scenesRestore(void);
extern zcl_sceneTable_t *zcl_scene_findEntry(u8 endpoint, u16 group, u8 scene);
extern status_t zcl_scene_copySceneEntry(u8 endpoint, copyScene_t *copy);
extern status_t zcl_scene_addSceneEntry(u8 endpoint, zcl_sceneEntry_t *scene);

#define CHECK(test) do { if (!(test)) { puts("Scene check failed: " #test); exit(1); } } while (0)

static zcl_sceneTable_t saved[ZCL_SCENE_TABLE_NUM];
static u8 count;

nv_sts_t zcl_sceneTable_save(void)
{
    memcpy(saved, g_zcl_sceneTab, sizeof(saved));
    return NV_SUCC;
}

nv_sts_t zcl_sceneTable_restore(void)
{
    memcpy(g_zcl_sceneTab, saved, sizeof(saved));
    return NV_SUCC;
}

status_t zcl_getAttrVal(u8 ep, u16 cluster, u16 attr, u16 *len, u8 *val)
{
    CHECK(ep == 1 && cluster == ZCL_CLUSTER_GEN_SCENES && attr == ZCL_ATTRID_SCENE_SCENE_COUNT);
    *len = 1;
    *val = count;
    return ZCL_STA_SUCCESS;
}

status_t zcl_setAttrVal(u8 ep, u16 cluster, u16 attr, u8 *val)
{
    CHECK(ep == 1 && cluster == ZCL_CLUSTER_GEN_SCENES && attr == ZCL_ATTRID_SCENE_SCENE_COUNT);
    count = *val;
    return ZCL_STA_SUCCESS;
}

int main(void)
{
    zcl_sceneEntry_t source = {.groupId=0x1234, .sceneId=2, .transTime=1,
                               .extFieldLen=8, .extField={6,0,1,1,8,0,1,5}};
    copyScene_t copy = {.groupIdFrom=0x1234, .sceneIdFrom=2, .groupIdTo=0x2345, .sceneIdTo=7};
    zcl_scene_sceneTabClear();
    CHECK(zcl_scene_addSceneEntry(1, &source) == ZCL_STA_SUCCESS);
    CHECK(zcl_scene_copySceneEntry(1, &copy) == ZCL_STA_SUCCESS && count == 2);
    zcl_scene_sceneTabClear();
    CHECK(!zcl_scene_findEntry(1, copy.groupIdTo, copy.sceneIdTo));
    CHECK(zcl_scenesRestore() == NV_SUCC);
    zcl_sceneTable_t *original = zcl_scene_findEntry(1, copy.groupIdFrom, copy.sceneIdFrom);
    zcl_sceneTable_t *duplicate = zcl_scene_findEntry(1, copy.groupIdTo, copy.sceneIdTo);
    CHECK(original && duplicate && duplicate != original);
    CHECK(memcmp(&original->scene, &source, sizeof(source)) == 0);
    source.groupId = copy.groupIdTo;
    source.sceneId = copy.sceneIdTo;
    CHECK(memcmp(&duplicate->scene, &source, sizeof(source)) == 0);
    /* Updating an existing destination must work even when the table is full. */
    for (u8 i = 2; i < ZCL_SCENE_TABLE_NUM; ++i) {
        zcl_sceneEntry_t extra = {.groupId=0x3456, .sceneId=i};
        CHECK(zcl_scene_addSceneEntry(1, &extra) == ZCL_STA_SUCCESS);
    }
    CHECK(count == ZCL_SCENE_TABLE_NUM);
    duplicate->scene.extField[7] = 46;
    CHECK(original->scene.extField[7] == 5);
    CHECK(zcl_scene_copySceneEntry(1, &copy) == ZCL_STA_SUCCESS);
    CHECK(duplicate->scene.extField[7] == 5 && count == ZCL_SCENE_TABLE_NUM);
    copy.sceneIdTo++;
    CHECK(zcl_scene_copySceneEntry(1, &copy) == ZCL_STA_INSUFFICIENT_SPACE);
    zcl_scene_sceneTabClear();
    copy.mode = 1;
    source.groupId = copy.groupIdFrom;
    for (u8 i = 1; i <= 2; ++i) {
        source.sceneId = i;
        CHECK(zcl_scene_addSceneEntry(1, &source) == ZCL_STA_SUCCESS);
    }
    CHECK(zcl_scene_copySceneEntry(1, &copy) == ZCL_STA_SUCCESS && count == 4);
    for (u8 i = 1; i <= 2; ++i) {
        CHECK(zcl_scene_findEntry(1, copy.groupIdFrom, i));
        CHECK(zcl_scene_findEntry(1, copy.groupIdTo, i));
    }
    puts("Verified Copy Scene with distinct destination IDs, original and destination data, and simulated scene-table reload.");
    return 0;
}
