/* Execute the production watchdog against the radio fixtures in rejoin_test.c. */
static int test_link_recovery(void)
{
    /* Start from fresh-device state for each policy variant. */
    fresh = 1;
    c01z_link_poll(900);
    fresh = 0;
    submissions = routes = 0;
    for (int i = 0; i <= LINK_VERIFIED; ++i) events[i] = 0;
    joined = 1;
#ifdef C01Z_PARENT_POLICY
    parent = c01z_coordinator_only ? 0 : 0x91ec;
#endif
    int prior_rejoins = attempts;
    u32 now = 2000;
    c01z_link_poll(now);
    CHECK(waiting && submissions == 1 && sizeof(zdo_node_descript_resp_t) == 17);
    zdo_node_descript_resp_t desc = {.seq_num = seq};
    zdo_zdpDataInd_t rsp = {.clusterId = NODE_DESC_RSP_CLID, .seq_num = seq,
                            .zpdu = (u8 *)&desc, .length = sizeof(desc)};
    c01z_link_response(&rsp);
    CHECK(!waiting && !misses);

#ifdef C01Z_DIRECT_LQI
    /* The SDK remains joined and rejects every local submission. */
    rejected = 1;
    for (int i = 0; i < 300; ++i) c01z_link_poll(now += 1000);
    CHECK(events[LINK_LOCAL_FAILURE] >= 4 && !misses && attempts > prior_rejoins && attempts <= prior_rejoins + 6);
    rejected = 0;
    c01z_link_poll(now += 16000);
    CHECK(waiting);
    desc.seq_num = rsp.seq_num = seq;
    c01z_link_response(&rsp);
    CHECK(!waiting && !cooldown && !local_failures);
    submissions = 1;
    prior_rejoins = attempts;
    for (int i = 0; i <= LINK_VERIFIED; ++i) events[i] = 0;
#endif
    /* Regression: the stack reports connectivity loss while still joined. */
    zbdemo_bdbCommissioningCb(BDB_LOSS_CONNECTIVITY, NULL);
    CHECK(!rejoinBackoffTimerEvt);
    c01z_link_poll(now += 100);
    CHECK(waiting && submissions == 2);
    c01z_link_response(&rsp);  /* old transaction */
    CHECK(waiting);
    desc.seq_num = rsp.seq_num = seq;
    rsp.src_addr = 0x91ec;
    c01z_link_response(&rsp);
    CHECK(waiting);
    rsp.src_addr = 0;
    rsp.length--;
    c01z_link_response(&rsp);
    CHECK(waiting);
    rsp.length++;
    rsp.clusterId = ACTIVE_EP_RSP_CLID;
    c01z_link_response(&rsp);
    CHECK(waiting);
    rsp.clusterId = NODE_DESC_RSP_CLID;
    rsp.status = ZDO_NOT_SUPPORTED;
    c01z_link_response(&rsp);
    CHECK(waiting);
    rsp.status = ZDO_SUCCESS;
    desc.nwk_addr_interest = 1;
    c01z_link_response(&rsp);
    CHECK(waiting);
    desc.nwk_addr_interest = 0;
    c01z_link_poll(now += RESPONSE_WINDOW);
    c01z_link_response(&rsp);  /* timed out */
    CHECK(misses == 1 && !waiting && attempts == prior_rejoins);
    rejected = 1;
    c01z_link_poll(now += 2000);
    CHECK(!waiting && misses == 1 && events[LINK_LOCAL_FAILURE] == 1);
    rejected = 0;
    c01z_link_poll(now += 3000);
    c01z_link_poll(now += RESPONSE_WINDOW);
    CHECK(misses == 2);
#if ZB_ROUTER_ROLE
    CHECK(routes == 1 && attempts == prior_rejoins);
    c01z_link_poll(now += RESPONSE_WINDOW);
    c01z_link_poll(now += RESPONSE_WINDOW);
    CHECK(misses == 3);
#else
    CHECK(!routes);
#endif
    CHECK(attempts == prior_rejoins + 1 && security_mode == REJOIN_SECURITY);
    c01z_link_poll(now += 2000);
    c01z_link_poll(now += RESPONSE_WINDOW);
    CHECK(attempts == prior_rejoins + 1 && cooldown);
    zbdemo_bdbCommissioningCb(BDB_COMMISSION_STA_SUCCESS, NULL);
    CHECK(misses && cooldown);
    c01z_link_poll(now += 2000);
    desc.seq_num = rsp.seq_num = seq;
    c01z_link_response(&rsp);
    CHECK(!waiting && !misses && !cooldown && events[LINK_VERIFIED] == 1);
    /* A silent route failure also triggers repair, with no stack indication. */
    for (int i = 0; i < 90; ++i) c01z_link_poll(now += 1000);
    CHECK(events[LINK_SECURE_REJOIN] >= 2 && attempts < prior_rejoins + 7);
    int submitted_before = submissions, started_before = attempts;
    zcl_attr_imageUpgradeStatus = IMAGE_UPGRADE_STATUS_DOWNLOAD_IN_PROGRESS;
    for (int i = 0; i < 75; ++i) c01z_link_poll(now += 1000);
    CHECK(submissions == submitted_before && attempts == started_before);
    zcl_attr_imageUpgradeStatus = IMAGE_UPGRADE_STATUS_NORMAL;
    fresh = 1;
    c01z_link_poll(now += 100);
    CHECK(!armed && !waiting && !misses);
    /* Cross the millisecond counter wrap with a probe in flight. */
    c01z_link_poll(now = 0xffffff00u);
    fresh = 0;
    c01z_link_poll(now += 1100);
    CHECK(waiting);
    c01z_link_poll(now += RESPONSE_WINDOW);
    CHECK(misses == 1);
#if ZB_ROUTER_ROLE
    /* A new route alone may restore service. A good probe stops escalation. */
    c01z_link_poll(now += 2000);
    c01z_link_poll(now += RESPONSE_WINDOW);
    int after_discovery = attempts;
    c01z_link_poll(now += RESPONSE_WINDOW);
    CHECK(waiting && misses == 2);
    desc.seq_num = rsp.seq_num = seq;
    c01z_link_response(&rsp);
    c01z_link_poll(now += 10000);
    CHECK(!waiting && !misses && attempts == after_discovery);
#endif
    return 0;
}
