/* Factory C01Z application. REA 7.0.0 and Ghidra 12.2 pseudocode.
 * Input SHA-256: 44dfe9789cd6baf2392a986b445091cb93988d2e4079ed9b97ac2e004691c7b6
 * Function names describe observed roles. Types and variable names are inferred.
 */

/* 0x1b1f0 */
void random_window_midnight_noop(void)

{
  return;
}

/* 0x1f7b8 */
undefined4 scene_endpoint_callback_return_zero(void)

{
  return 0;
}

/* 0x231ac */
void peer_leave_notification_noop(void)

{
  return;
}

/* 0x231b0 */
void parent_poll_confirmation_noop(void)

{
  return;
}

/* 0x24dcc */
void disable_interrupts_and_stop_on_diagnostic(void)

{
  do {
                    /* WARNING: Do nothing block with infinite loop */
  } while( true );
}

/* 0x3092c */
void discovery_completion_notification_noop(void)

{
  return;
}

/* 0x30c98 */
void aps_data_indication_observer_noop(void)

{
  return;
}

/* 0x30c9c */
void network_data_indication_observer_noop(void)

{
  return;
}

/* 0x30ca0 */
void finding_binding_identify_notification_noop(void)

{
  return;
}

/* 0x30ca4 */
void finding_binding_peer_notification_noop(void)

{
  return;
}

/* 0x31310 */
/* WARNING: Globals starting with '_' overlap smaller symbols at the same address */

void clear_touchlink_allocation_ranges(void)

{
  _DAT_00847e88 = 0;
  _DAT_00847e8a = 0;
  _DAT_00847e8c = 0;
  _DAT_00847e8e = 0;
  return;
}

/* 0x3255c */
/* WARNING: Globals starting with '_' overlap smaller symbols at the same address */

bool start_uart_dma_transmit_if_ready(undefined2 param_1)

{
  bool bVar1;

  bVar1 = (int)((uint)DAT_0080009e << 0x1f) < 0;
  if (bVar1) {
    DAT_00800c24 = DAT_00800c24 | 2;
    _DAT_00800c04 = param_1;
  }
  return bVar1;
}

/* 0x471cc */
void touchlink_information_notification_noop(void)

{
  return;
}

/* 0x48d10 */
void deferred_buffer_callback_noop(void)

{
  return;
}
