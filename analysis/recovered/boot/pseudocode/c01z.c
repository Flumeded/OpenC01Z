
/* entry 00000000 */

/* jumps to startup at 0x86 */

void boot_reset_vector(void)

{
  undefined1 *puVar1;
  undefined *puVar2;
  undefined4 uVar3;
  undefined1 uVar4;
  int iVar5;
  
  *(uint *)PTR_DAT_00000168 = (uint)PTR_DAT_0000016c | 0x16e00;
  puVar1 = DAT_0000010c;
  setExecutionMode(DAT_000000f4);
  setExecutionMode(DAT_000000f8);
  uVar4 = (undefined1)((uint)DAT_00000118 >> 8);
  *DAT_0000010c = uVar4;
  puVar1[1] = uVar4;
  uVar3 = DAT_00000144;
  puVar2 = PTR_DAT_00000140;
  *(undefined4 *)PTR_DAT_00000140 = DAT_00000144;
  uVar4 = (undefined1)((uint)uVar3 >> 0x18);
  puVar2[4] = uVar4;
  puVar2[5] = uVar4;
  puVar2 = PTR_DAT_0000014c;
  PTR_DAT_0000014c[1] = 0;
  *puVar2 = 0xab;
  iVar5 = 0;
  do {
    iVar5 = iVar5 + 1;
  } while (iVar5 < 7);
  puVar2[1] = 1;
  puVar2 = PTR_DAT_0000013c;
  *PTR_DAT_0000013c = (char)DAT_00000138;
  puVar2[2] = 0x40;
  do {
  } while ((puVar2[2] & 1) == 1);
  factory_boot_dispatch(0,puVar2,puVar2[1]);
  do {
                    /* WARNING: Do nothing block with infinite loop */
  } while( true );
}



/* entry 00000010 */

/* jumps to IRQ entry at 0x170 */

undefined4 boot_irq_vector(undefined4 param_1)

{
  getState(param_1);
  empty_boot_interrupt_hook();
  setState(param_1);
  return param_1;
}



/* entry 00000086 */

/* sets stacks, restores memory, calls boot dispatcher at 0xec */

void boot_reset(void)

{
  undefined1 *puVar1;
  undefined *puVar2;
  undefined4 uVar3;
  undefined1 uVar4;
  int iVar5;
  
  *(uint *)PTR_DAT_00000168 = (uint)PTR_DAT_0000016c | 0x16e00;
  puVar1 = DAT_0000010c;
  setExecutionMode(DAT_000000f4);
  setExecutionMode(DAT_000000f8);
  uVar4 = (undefined1)((uint)DAT_00000118 >> 8);
  *DAT_0000010c = uVar4;
  puVar1[1] = uVar4;
  uVar3 = DAT_00000144;
  puVar2 = PTR_DAT_00000140;
  *(undefined4 *)PTR_DAT_00000140 = DAT_00000144;
  uVar4 = (undefined1)((uint)uVar3 >> 0x18);
  puVar2[4] = uVar4;
  puVar2[5] = uVar4;
  puVar2 = PTR_DAT_0000014c;
  PTR_DAT_0000014c[1] = 0;
  *puVar2 = 0xab;
  iVar5 = 0;
  do {
    iVar5 = iVar5 + 1;
  } while (iVar5 < 7);
  puVar2[1] = 1;
  puVar2 = PTR_DAT_0000013c;
  *PTR_DAT_0000013c = (char)DAT_00000138;
  puVar2[2] = 0x40;
  do {
  } while ((puVar2[2] & 1) == 1);
  factory_boot_dispatch(0,puVar2,puVar2[1]);
  do {
                    /* WARNING: Do nothing block with infinite loop */
  } while( true );
}



/* entry 00000170 */

/* saves state, calls empty handler 0x6610, restores IRQ state */

undefined4 boot_irq_entry(undefined4 param_1)

{
  getState(param_1);
  empty_boot_interrupt_hook();
  setState(param_1);
  return param_1;
}



/* entry 00006000 */

/* reads tick counter and compares elapsed to argument times 16 */

void delay_us_16ticks(int param_1)

{
  do {
  } while ((uint)(*(int *)PTR_DAT_00006010 - *(int *)PTR_DAT_00006010) <= (uint)(param_1 << 4));
  return;
}



/* entry 00006014 */

/* waits on bit 7 of analog 0xcf, copies analog 0xcb to 0x33 */

void analog_calibration_sequence(void)

{
  int iVar1;
  undefined4 uVar2;
  
  analog_write(200,0x80);
  update_analog_bit_field(0x30,1,7,7);
  analog_write(199,0xe);
  analog_write(199,0xf);
  do {
    iVar1 = analog_read(0xcf);
  } while (-1 < iVar1 << 0x18);
  uVar2 = analog_read(0xcb);
  analog_write(0x33,uVar2);
  update_analog_bit_field(0x30,0,7,7);
  analog_write(199,0xe);
  return;
}



/* entry 00006068 */

/* sends three address bytes in order high, middle, low */

void spi_send_address24(undefined4 param_1)

{
  *PTR_DAT_000060a0 = (char)((uint)param_1 >> 0x10);
  do {
  } while ((*PTR_DAT_000060a4 & 0x10) != 0);
  *PTR_DAT_000060a0 = (char)((uint)param_1 >> 8);
  do {
  } while ((*PTR_DAT_000060a4 & 0x10) != 0);
  *PTR_DAT_000060a0 = (char)param_1;
  do {
  } while ((*PTR_DAT_000060a4 & 0x10) != 0);
  return;
}



/* entry 000060a8 */

/* switches chip select and sends opcode, polls busy */

void spi_begin_opcode(undefined1 param_1)

{
  undefined *puVar1;
  
  puVar1 = PTR_DAT_000060cc;
  *PTR_DAT_000060cc = 1;
  delay_us_16ticks(1);
  *puVar1 = 0;
  *PTR_DAT_000060d0 = param_1;
  do {
  } while ((*puVar1 & 0x10) != 0);
  return;
}



/* entry 000060d4 */

/* polls SPI read-status opcode and status bit zero */

void spi_wait_flash_ready(void)

{
  undefined *puVar1;
  undefined *puVar2;
  int iVar3;
  
  delay_us_16ticks(100);
  spi_begin_opcode(5);
  puVar2 = PTR_DAT_00006114;
  puVar1 = PTR_DAT_00006110;
  iVar3 = DAT_0000610c;
  do {
    *puVar1 = 0;
    do {
    } while ((*puVar2 & 0x10) != 0);
  } while (((*puVar1 & 1) != 0) && (iVar3 = iVar3 + -1, iVar3 != 0));
  *PTR_DAT_00006114 = 1;
  return;
}



/* entry 00006118 */

/* SPI driver called in 4 KiB increments by state 2 */

void boot_flash_sector_erase(undefined4 param_1)

{
  undefined1 uVar1;
  undefined *puVar2;
  
  puVar2 = PTR_DAT_00006144;
  uVar1 = *PTR_DAT_00006144;
  *PTR_DAT_00006144 = 0;
  spi_begin_opcode(6);
  spi_begin_opcode(0x20);
  spi_send_address24(param_1);
  *PTR_DAT_00006148 = 1;
  spi_wait_flash_ready();
  *puVar2 = uVar1;
  return;
}



/* entry 0000614c */

/* state 3 copies pages of 256 bytes into the app slot */

void boot_flash_page_program(undefined4 param_1,uint param_2,int param_3)

{
  undefined1 uVar1;
  undefined *puVar2;
  undefined *puVar3;
  uint uVar4;
  
  uVar1 = *PTR_DAT_0000619c;
  *PTR_DAT_0000619c = 0;
  spi_begin_opcode(6);
  spi_begin_opcode(2);
  spi_send_address24(param_1);
  puVar3 = PTR_DAT_000061a4;
  puVar2 = PTR_DAT_000061a0;
  if (param_2 != 0) {
    uVar4 = 0;
    do {
      *puVar2 = *(undefined1 *)(param_3 + uVar4);
      do {
      } while ((*puVar3 & 0x10) != 0);
      uVar4 = uVar4 + 1;
    } while (uVar4 < param_2);
  }
  *PTR_DAT_000061a4 = 1;
  spi_wait_flash_ready();
  *PTR_DAT_0000619c = uVar1;
  return;
}



/* entry 000061a8 */

/* 0x676a reads 256 bytes from the staging slot */

void boot_flash_read(undefined4 param_1,int param_2,int param_3)

{
  undefined1 uVar1;
  undefined *puVar2;
  undefined *puVar3;
  undefined *puVar4;
  int iVar5;
  
  uVar1 = *PTR_DAT_00006214;
  *PTR_DAT_00006214 = 0;
  spi_begin_opcode(3);
  spi_send_address24(param_1);
  *PTR_DAT_00006218 = 0;
  puVar3 = PTR_DAT_0000621c;
  do {
  } while ((*PTR_DAT_0000621c & 0x10) != 0);
  *PTR_DAT_0000621c = 10;
  puVar4 = PTR_DAT_0000621c;
  puVar2 = PTR_DAT_00006218;
  do {
  } while ((*puVar3 & 0x10) != 0);
  if (param_2 != 0) {
    iVar5 = 0;
    do {
      *(undefined *)(param_3 + iVar5) = *puVar2;
      do {
      } while ((*puVar4 & 0x10) != 0);
      iVar5 = iVar5 + 1;
    } while (iVar5 != param_2);
  }
  *PTR_DAT_0000621c = 1;
  *PTR_DAT_00006214 = uVar1;
  return;
}



/* entry 00006220 */

/* reads flash status while preserving interrupt mask */

undefined1 spi_read_flash_status(void)

{
  undefined1 uVar1;
  undefined1 uVar2;
  
  uVar1 = *PTR_DAT_00006250;
  *PTR_DAT_00006250 = 0;
  spi_begin_opcode(5);
  *PTR_DAT_00006254 = 0;
  do {
  } while ((*PTR_DAT_00006258 & 0x10) != 0);
  uVar2 = *PTR_DAT_00006254;
  PTR_DAT_00006254[1] = 1;
  *PTR_DAT_00006250 = uVar1;
  return uVar2;
}



/* entry 0000625c */

/* writes status, waits, reads it back */

undefined1 spi_set_flash_status(undefined1 param_1)

{
  undefined1 uVar1;
  byte bVar2;
  undefined1 uVar3;
  undefined *puVar4;
  
  uVar1 = *PTR_DAT_000062b8;
  *PTR_DAT_000062b8 = 0;
  spi_begin_opcode(6);
  spi_begin_opcode(1);
  *PTR_DAT_000062bc = param_1;
  puVar4 = PTR_DAT_000062c0;
  do {
    bVar2 = *PTR_DAT_000062c0;
  } while ((bVar2 & 0x10) != 0);
  *PTR_DAT_000062c0 = 1;
  spi_wait_flash_ready();
  delay_us_16ticks(100);
  spi_begin_opcode(5);
  *PTR_DAT_000062bc = bVar2 & 0x10;
  do {
  } while ((*puVar4 & 0x10) != 0);
  uVar3 = *PTR_DAT_000062bc;
  PTR_DAT_000062bc[1] = 1;
  *PTR_DAT_000062b8 = uVar1;
  return uVar3;
}



/* entry 000062c4 */

/* sends address-bearing operation with opcode 0x52 */

void spi_block_command_52(undefined4 param_1)

{
  undefined1 uVar1;
  undefined *puVar2;
  
  puVar2 = PTR_DAT_000062f0;
  uVar1 = *PTR_DAT_000062f0;
  *PTR_DAT_000062f0 = 0;
  spi_begin_opcode(6);
  spi_begin_opcode(0x52);
  spi_send_address24(param_1);
  *PTR_DAT_000062f4 = 1;
  spi_wait_flash_ready();
  *puVar2 = uVar1;
  return;
}



/* entry 000062f8 */

/* sends address-bearing operation with opcode 0xd8 */

void spi_block_command_d8(undefined4 param_1)

{
  undefined1 uVar1;
  undefined *puVar2;
  
  puVar2 = PTR_DAT_00006324;
  uVar1 = *PTR_DAT_00006324;
  *PTR_DAT_00006324 = 0;
  spi_begin_opcode(6);
  spi_begin_opcode(0xd8);
  spi_send_address24(param_1);
  *PTR_DAT_00006328 = 1;
  spi_wait_flash_ready();
  *puVar2 = uVar1;
  return;
}



/* entry 0000632c */

/* sends opcode 0xb9 */

void spi_enter_deep_power_down(void)

{
  undefined1 uVar1;
  undefined *puVar2;
  
  puVar2 = PTR_DAT_0000634c;
  uVar1 = *PTR_DAT_0000634c;
  *PTR_DAT_0000634c = 0;
  spi_begin_opcode(0xb9);
  *PTR_DAT_00006350 = 1;
  delay_us_16ticks(1);
  *puVar2 = uVar1;
  return;
}



/* entry 00006354 */

/* sends opcode 0xab */

void spi_release_deep_power_down(void)

{
  undefined1 uVar1;
  undefined *puVar2;
  undefined *puVar3;
  
  puVar2 = PTR_DAT_00006374;
  uVar1 = *PTR_DAT_00006374;
  *PTR_DAT_00006374 = 0;
  spi_begin_opcode(0xab);
  puVar3 = PTR_DAT_00006378;
  *PTR_DAT_00006378 = 1;
  spi_wait_flash_ready();
  *puVar3 = 1;
  *puVar2 = uVar1;
  return;
}



/* entry 0000637c */

/* sends opcode 0x81 and caller address */

void spi_address_command_81(undefined4 param_1)

{
  undefined1 uVar1;
  undefined *puVar2;
  
  puVar2 = PTR_DAT_000063a8;
  uVar1 = *PTR_DAT_000063a8;
  *PTR_DAT_000063a8 = 0;
  spi_begin_opcode(6);
  spi_begin_opcode(0x81);
  spi_send_address24(param_1);
  *PTR_DAT_000063ac = 1;
  spi_wait_flash_ready();
  *puVar2 = uVar1;
  return;
}



/* entry 000063b0 */

/* sends opcode 0x60 and polls for completion */

void spi_command_60(void)

{
  undefined1 uVar1;
  undefined *puVar2;
  
  puVar2 = PTR_DAT_000063d4;
  uVar1 = *PTR_DAT_000063d4;
  *PTR_DAT_000063d4 = 0;
  spi_begin_opcode(6);
  spi_begin_opcode(0x60);
  *PTR_DAT_000063d8 = 1;
  spi_wait_flash_ready();
  *puVar2 = uVar1;
  return;
}



/* entry 000063dc */

/* issues 0xb9 before analog register changes and 0xab on exit */

void sequence_flash_sleep_and_analog_power(void)

{
  undefined *puVar1;
  uint local_c;
  
  analog_write(0x34,0x87);
  puVar1 = PTR_DAT_00006488;
  *PTR_DAT_00006488 = 0;
  puVar1[-1] = 0xb9;
  local_c = 0;
  do {
    local_c = local_c + 1;
  } while (local_c < 2);
  *PTR_DAT_00006488 = 1;
  *PTR_DAT_0000648c = 0;
  analog_write(0xb,0x38);
  analog_write(0x82,0xc);
  *PTR_DAT_00006490 = 0x81;
  local_c = 0;
  do {
    local_c = local_c + 1;
  } while (local_c < 0x30);
  analog_write(0x82,100);
  analog_write(0xb,0x3b);
  *PTR_DAT_0000648c = 0xf;
  puVar1 = PTR_DAT_00006488;
  *PTR_DAT_00006488 = 0;
  puVar1[-1] = 0xab;
  local_c = 0;
  do {
    local_c = local_c + 1;
  } while (local_c < 2);
  *PTR_DAT_00006488 = 1;
  analog_write(0x34,0x80);
  return;
}



/* entry 00006494 */

/* retries hardware snapshots until adjacent readings pass consistency tests */

uint read_stable_counter(void)

{
  undefined *puVar1;
  undefined *puVar2;
  uint uVar3;
  int iVar4;
  uint uVar5;
  
  *PTR_DAT_000064f0 = 0x28;
  puVar2 = PTR_DAT_000064f8;
  puVar1 = PTR_DAT_000064f4;
  iVar4 = 0;
  uVar5 = 0;
  do {
    *puVar1 = 8;
    do {
    } while ((*puVar1 & 8) != 0);
    uVar3 = *(uint *)puVar2;
    if (iVar4 != 0) {
      if (uVar3 - uVar5 < 2) {
        return uVar3;
      }
      if ((uVar5 ^ uVar3) == 1) {
        return uVar5;
      }
    }
    iVar4 = iVar4 + 1;
    uVar5 = uVar3;
  } while( true );
}



/* entry 000064fc */

/* applies 23 register commands using 0x68b8 */

void apply_boot_register_config(void)

{
  undefined *puVar1;
  
  run_boot_command_table(PTR_DAT_00006518,0x17);
  *PTR_DAT_0000651c = 1;
  puVar1 = PTR_DAT_00006520;
  *PTR_DAT_00006520 = 0;
  puVar1[1] = 0;
  return;
}



/* entry 00006524 */

/* full-body archive match, updates two analog bits */

void cpu_set_gpio_wakeup(uint param_1,char param_2,int param_3)

{
  uint uVar1;
  uint uVar2;
  uint uVar3;
  uint uVar4;
  
  uVar2 = param_1 & 0xff;
  uVar3 = (param_1 & 0xffff) >> 8;
  uVar4 = uVar3 + 0x21 & 0xff;
  uVar1 = analog_read(uVar4);
  if (param_2 == '\0') {
    uVar1 = uVar1 | uVar2;
  }
  else {
    uVar1 = uVar1 & ~uVar2;
  }
  analog_write(uVar4,uVar1 & 0xff);
  uVar3 = uVar3 + 0x27 & 0xff;
  uVar1 = analog_read(uVar3);
  if (param_3 == 0) {
    uVar1 = uVar1 & ~uVar2;
  }
  else {
    uVar1 = uVar2 | uVar1;
  }
  analog_write(uVar3,uVar1 & 0xff);
  return;
}



/* entry 0000658c */

/* unique SDK linked-code pattern, analog register read */

undefined1 analog_read(undefined1 param_1)

{
  undefined1 uVar1;
  undefined1 uVar2;
  undefined *puVar3;
  
  uVar1 = *PTR_DAT_000065bc;
  *PTR_DAT_000065bc = 0;
  *PTR_DAT_000065c0 = param_1;
  puVar3 = PTR_DAT_000065c4;
  *PTR_DAT_000065c4 = 0x40;
  do {
  } while ((*puVar3 & 1) != 0);
  uVar2 = *PTR_DAT_000065c8;
  PTR_DAT_000065c8[1] = *puVar3 & 1;
  *PTR_DAT_000065bc = uVar1;
  return uVar2;
}



/* entry 000065cc */

/* unique SDK linked-code pattern, analog register write */

void analog_write(undefined1 param_1,undefined1 param_2)

{
  undefined1 uVar1;
  undefined *puVar2;
  
  uVar1 = *PTR_DAT_00006600;
  *PTR_DAT_00006600 = 0;
  puVar2 = PTR_DAT_00006604;
  *PTR_DAT_00006604 = param_1;
  puVar2[1] = param_2;
  puVar2 = PTR_DAT_00006608;
  *PTR_DAT_00006608 = 0x60;
  do {
  } while ((*puVar2 & 1) != 0);
  *PTR_DAT_00006608 = *puVar2 & 1;
  *PTR_DAT_00006600 = uVar1;
  return;
}



/* entry 00006610 */

/* returns immediately */

void empty_boot_interrupt_hook(void)

{
  return;
}



/* entry 00006614 */

/* check word equals source address plus state, 12-byte record at 0xf7000 */

void persist_boot_record(void)

{
  boot_flash_sector_erase(0xf7000);
  *(uint *)PTR_DAT_00006634 = (uint)(byte)PTR_DAT_00006634[8] + *(int *)(PTR_DAT_00006634 + 4);
  boot_flash_page_program(0xf7000,0xc);
  return;
}



/* entry 00006638 */

/* 0x66c0 reads jump table 0x6978, indexed by the validated record at 0xf7000 */

void factory_boot_dispatch(void)

{
  undefined *puVar1;
  undefined *puVar2;
  undefined4 uVar3;
  
  apply_boot_register_config();
  select_boot_clock(4);
  puVar2 = PTR_DAT_0000680c;
  *(uint *)PTR_DAT_0000680c = DAT_00006810 & *(uint *)PTR_DAT_0000680c;
  set_boot_timer_threshold(DAT_00006814);
  *(uint *)puVar2 = *(uint *)puVar2 | 0x40;
  *(uint *)puVar2 = *(uint *)puVar2 | 0x800000;
  puVar2 = PTR_DAT_00006818;
  uVar3 = boot_flash_read(0xf7000,0xc,PTR_DAT_00006818);
  if ((*(int *)(puVar2 + 4) == -1) ||
     (puVar1 = PTR_PTR_0000681c, *(int *)puVar2 != (uint)(byte)puVar2[8] + *(int *)(puVar2 + 4))) {
    puVar2[8] = 0;
    puVar1 = PTR_PTR_0000681c;
  }
  while (4 < (byte)puVar2[8]) {
    puVar2[8] = 0;
  }
                    /* WARNING: Could not recover jumptable at 0x000066c0. Too many branches */
                    /* WARNING: Treating indirect jump as call */
  (**(code **)(puVar1 + (uint)(byte)puVar2[8] * 4))
            (uVar3,puVar1,8,*(code **)(puVar1 + (uint)(byte)puVar2[8] * 4),0x100);
  return;
}



/* entry 00006830 */

/* single tjex r3 instruction, called with 0xa000 on the marker-missing branch */

void branch_to_r3(void)

{
  code *UNRECOVERED_JUMPTABLE;
  
                    /* WARNING: Could not recover jumptable at 0x00006830. Too many branches */
                    /* WARNING: Treating indirect jump as call */
  (*UNRECOVERED_JUMPTABLE)();
  return;
}



/* entry 00006834 */

/* switch over mode, writes clock registers */

void select_boot_clock(undefined1 param_1)

{
  undefined *puVar1;
  undefined1 uVar2;
  
  puVar1 = PTR_DAT_00006874;
  switch(param_1) {
  case 0:
    uVar2 = 0x44;
    break;
  case 1:
    uVar2 = 0x43;
    break;
  case 2:
    uVar2 = 0x42;
    break;
  case 3:
    uVar2 = 0x60;
    break;
  case 4:
    uVar2 = 0x20;
    break;
  default:
    uVar2 = 0;
  }
  *PTR_DAT_00006874 = uVar2;
  puVar1[10] = puVar1[10] & 0xfe;
  *(undefined2 *)PTR_DAT_00006878 = 8000;
  return;
}



/* entry 00006880 */

/* computes timer threshold and updates a control register bit field */

void set_boot_timer_threshold(int param_1)

{
  undefined *puVar1;
  int iVar2;
  uint *puVar3;
  
  iVar2 = *(int *)PTR_DAT_000068a8;
  *(ushort *)PTR_DAT_000068ac = (ushort)((uint)(param_1 * iVar2) >> 0x12);
  puVar1 = PTR_DAT_000068b0;
  *(undefined4 *)PTR_DAT_000068b0 = 0;
  puVar3 = (uint *)(puVar1 + -0x18);
  *puVar3 = DAT_000068b4 & *puVar3;
  *puVar3 = ((uint)(param_1 * iVar2) >> 0x12) << 9 | *puVar3;
  return;
}



/* entry 000068b8 */

/* applies register writes, delays or analog writes from four-byte command records */

int run_boot_command_table(ushort *param_1,int param_2)

{
  ushort uVar1;
  byte bVar2;
  int iVar3;
  
  if (0 < param_2) {
    iVar3 = 0;
    do {
      while( true ) {
        uVar1 = *param_1;
        if ((*(byte *)((int)param_1 + 3) & 0x40) == 0) break;
        bVar2 = *(byte *)((int)param_1 + 3) & 0x3f;
        if (bVar2 != 3) {
          if (bVar2 == 8) {
            analog_write(uVar1 & 0xff);
          }
          else if (bVar2 == 7) {
            delay_us_16ticks((uint)CONCAT21(uVar1,(char)param_1[1]));
          }
          break;
        }
        *(char *)((uVar1 | 0x800000) + 0x800000) = (char)param_1[1];
        iVar3 = iVar3 + 1;
        param_1 = param_1 + 2;
        if (param_2 <= iVar3) {
          return param_2;
        }
      }
      iVar3 = iVar3 + 1;
      param_1 = param_1 + 2;
    } while (iVar3 < param_2);
  }
  return param_2;
}



/* entry 00006938 */

/* read-modify-write with caller-supplied bit range */

void update_analog_bit_field(undefined1 param_1,uint param_2,uint param_3,uint param_4)

{
  uint uVar1;
  uint uVar2;
  
  param_4 = param_4 & 0xff;
  uVar1 = analog_read(param_1);
  uVar2 = (1 << ((param_3 & 0xff) + 1) - param_4) - 1;
  analog_write(param_1,(uVar1 & ~(uVar2 << param_4) | (param_2 & 0xff & uVar2) << param_4) & 0xff);
  return;
}


