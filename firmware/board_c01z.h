#pragma once

#define C01Z_HARDWARE_VERSION 1

#define COLOR_RGB_SUPPORT 0
#define COLOR_CCT_SUPPORT 0
#define BRIGHTNESS_SUPPORT 1

#define ZCL_BASIC_MODEL_ID {8,'C','0','1','Z','-','D','e','v'}
#define ZCL_BASIC_MFG_NAME {5,'L','o','c','a','l'}
#if defined(C01Z_DIRECT_LQI)
#define ZCL_BASIC_SW_BUILD_ID {5,'0','.','6','.','1'}
#elif defined(C01Z_PARENT_TRACE)
#define ZCL_BASIC_SW_BUILD_ID {8,'0','.','5','.','4','-','Q','A'}
#elif defined(C01Z_LINK_RECOVERY) && defined(C01Z_PARENT_POLICY)
#define ZCL_BASIC_SW_BUILD_ID {8,'0','.','5','.','4','-','E','D'}
#elif defined(C01Z_LINK_RECOVERY)
#define ZCL_BASIC_SW_BUILD_ID {5,'0','.','5','.','3'}
#elif defined(C01Z_PARENT_POLICY)
#define ZCL_BASIC_SW_BUILD_ID {5,'0','.','5','.','2'}
#elif defined(C01Z_PUBLIC)
#define ZCL_BASIC_SW_BUILD_ID {5,'0','.','5','.','1'}
#elif defined(C01Z_SLOT)
#define ZCL_BASIC_SW_BUILD_ID {5,'0','.','4','.','2'}
#else
#define ZCL_BASIC_SW_BUILD_ID {5,'0','.','3','.','1'}

#endif

// The factory ZT3L profile maps c_pin=4 to PB4 (ZTU pad 11).
#define COOL_LIGHT_PWM_CHANNEL PWM4_ID
#define COOL_LIGHT_PWM_SET() gpio_set_func(GPIO_PB4, AS_PWM4)
#define PB4_FUNC AS_GPIO
#define PB4_DATA_OUT 0
#define PB4_OUTPUT_ENABLE 1
#define PB4_INPUT_ENABLE 0

// The B85 SDK requires this for its ZB-flash-only voltage check. PC5 is not bonded to a ZTU pad.
#define VOLTAGE_DETECT_ADC_PIN GPIO_PC5

#define C01Z_PWM_CLOCK_HZ (CLOCK_SYS_CLOCK_HZ / 2)
#define C01Z_PWM_PERIOD (C01Z_PWM_CLOCK_HZ / 500)
#if C01Z_PWM_PERIOD != 48000
#error Unexpected C01Z PWM clock
#endif
