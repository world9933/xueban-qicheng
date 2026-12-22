#pragma once
#include <stdbool.h>
#include <stdint.h>
#include "lvgl.h"
void board_init(void);
int board_width(void);
int board_height(void);
uint16_t board_panel_id(void);
const char *board_touch_id(void);
uint32_t board_touch_count(void);
uint32_t board_frames(void);
uint16_t *board_framebuffer(void);
void board_inject_touch(int x, int y, bool down);
