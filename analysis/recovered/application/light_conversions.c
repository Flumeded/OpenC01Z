/* Reconstructed from the C01Z factory application. The float factors and double
 * rounding constant preserve the different precisions used by its TC32 code. */
#include <stdint.h>

uint16_t zigbee_hue_to_degrees(uint8_t hue)
{
    uint16_t degrees = (unsigned int)hue * (360.0f / 254.0f) + 0.5;
    return degrees > 360 ? 360 : degrees;
}

uint16_t zigbee_saturation_to_internal(uint8_t saturation)
{
    uint16_t scaled = (unsigned int)saturation * (1000.0f / 254.0f) + 0.5;
    return scaled > 1000 ? 1000 : scaled;
}

uint8_t degrees_to_zigbee_hue(uint16_t degrees)
{
    uint8_t hue = (uint32_t)((unsigned int)degrees * (254.0f / 360.0f) + 0.5);
    return hue == 255 ? 254 : hue;
}

uint8_t internal_saturation_to_zigbee(uint16_t saturation)
{
    uint8_t scaled = (uint32_t)((unsigned int)saturation * (254.0f / 1000.0f) + 0.5);
    return scaled == 255 ? 254 : scaled;
}

uint16_t zigbee_level_to_internal(uint8_t level)
{
    uint16_t scaled = (unsigned int)level * (1000.0f / 254.0f) + 0.5;
    return scaled > 1000 ? 1000 : scaled;
}

uint8_t internal_level_to_zigbee(uint16_t level)
{
    return (uint32_t)((unsigned int)level * (254.0f / 1000.0f) + 0.5);
}

uint16_t mireds_to_white_temperature_level(uint16_t mireds)
{
    if (mireds > 500) mireds = 500;
    else if (mireds < 153) return 1000;
    return (mireds - 500) * (-1000.0f / 347.0f) + 0.5;
}

uint16_t white_temperature_level_to_mireds(uint16_t level)
{
    if (level > 1000) level = 1000;
    return (500.0f - (level * 347) * 0.001f) + 0.5;
}

/* These two adjacent helpers fit their original TC32 sections at -O2. */
__attribute__((optimize("O2")))
uint16_t directed_hue_distance(unsigned direction, unsigned from, unsigned to)
{
    if (from == to) return 0;
    if (direction == 0) {
        if (from < to) return to - from;
        return to - from + 360;
    }
    if (from > to) return from - to;
    return from + 360 - to;
}

extern uint32_t bounded_stack_random(uint32_t limit);

__attribute__((optimize("O2")))
void select_light_report_mode_and_delay(unsigned request, uint8_t *mode, uint32_t *delay)
{
    if (request == 1) {
        *mode = 1;
        *delay = 36000 + bounded_stack_random(30000);
    } else {
        *mode = 2;
        *delay = 0;
    }
}
