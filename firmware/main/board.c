/* DNESP32S3 hardware mapping/timings from ALIENTEK's 23_rgb / 24_touch.
 * Dedicated touch UI port: two I2C buses, GT9xxx polling, RGB565 + PSRAM.
 */
#include "board.h"
#include "board_expander.h"
#include "acceptance_test.h"
#include <string.h>
#include <stdlib.h>
#include "driver/gpio.h"
#include "driver/i2c.h"
#include "esp_lcd_panel_rgb.h"
#include "esp_lcd_panel_ops.h"
#include "esp_heap_caps.h"
#include "esp_timer.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"

static const char *TAG="board";
static esp_lcd_panel_handle_t panel;
static uint16_t panel_id, *framebuffer;
static int width,height;
static uint8_t touch_addr=0x14;
static char touch_id[5];
static uint32_t touch_count,frame_count;
static bool injected,inject_down;
static int inject_x,inject_y;

static void bus_init(int port,int sda,int scl) {
    i2c_config_t c={.mode=I2C_MODE_MASTER,.sda_io_num=sda,.scl_io_num=scl,
        .sda_pullup_en=GPIO_PULLUP_ENABLE,.scl_pullup_en=GPIO_PULLUP_ENABLE,.master.clk_speed=400000};
    ESP_ERROR_CHECK(i2c_param_config(port,&c));
    ESP_ERROR_CHECK(i2c_driver_install(port,c.mode,0,0,0));
}
static void ex_pin(uint16_t mask,bool on) {
    ESP_ERROR_CHECK(board_expander_set_output(mask,on));
}
static esp_err_t gt_read(uint16_t reg,uint8_t *data,size_t count) {
    uint8_t b[]={reg>>8,reg&255};
    return i2c_master_write_read_device(1,touch_addr,b,2,data,count,pdMS_TO_TICKS(25));
}
static esp_err_t gt_write(uint16_t reg,uint8_t value) {
    uint8_t b[]={reg>>8,reg&255,value};
    return i2c_master_write_to_device(1,touch_addr,b,3,pdMS_TO_TICKS(25));
}
static void touch_read(lv_indev_drv_t *drv,lv_indev_data_t *data) {
    (void)drv;
    static bool down;
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
    static bool injected_down_reported;
#endif
    static int x,y;
    if(injected) {
        data->point.x=inject_x; data->point.y=inject_y;
        data->state=inject_down?LV_INDEV_STATE_PR:LV_INDEV_STATE_REL;
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
        if(inject_down&&!injected_down_reported) {
            injected_down_reported=true;
            acceptance_test_note_touch_event(inject_x,inject_y,true);
        }
#endif
        if(!inject_down) {
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
            injected_down_reported=false;
#endif
            injected=false;
        }
        return;
    }
    uint8_t status=0,p[4];
    if(gt_read(0x814e,&status,1)==ESP_OK && (status&0x80)) {
        bool next=(status&15)>0 && (status&15)<=5;
        if(next && gt_read(0x8150,p,4)==ESP_OK) {
            int nx=p[0]|p[1]<<8,ny=p[2]|p[3]<<8;
            if(nx<width && ny<height) {
                x=nx;y=ny;
                if(!down) {
                    ++touch_count;
                    ESP_LOGI(TAG,"TOUCH down x=%d y=%d count=%lu",x,y,(unsigned long)touch_count);
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
                    acceptance_test_note_touch_event(x,y,false);
#endif
                }
            } else next=false;
        }
        down=next;
        gt_write(0x814e,0);
    }
    data->point.x=x;data->point.y=y;data->state=down?LV_INDEV_STATE_PR:LV_INDEV_STATE_REL;
}
static void flush(lv_disp_drv_t *drv,const lv_area_t *area,lv_color_t *colors) {
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
    bool last=lv_disp_flush_is_last(drv);
#endif
    ESP_ERROR_CHECK(esp_lcd_panel_draw_bitmap(panel,area->x1,area->y1,area->x2+1,area->y2+1,colors));
    ++frame_count;
    lv_disp_flush_ready(drv);
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
    acceptance_test_note_flush_done(esp_timer_get_time(),last);
#endif
}
static void tick(void *arg) {(void)arg;lv_tick_inc(2);}

void board_init(void) {
    ESP_ERROR_CHECK(board_expander_init_safe());
    ex_pin(BOARD_EXPANDER_LCD_BL_MASK,false);
    ex_pin(BOARD_EXPANDER_TOUCH_RESET_MASK,true);
    gpio_config_t pins={.pin_bit_mask=(1ULL<<14)|(1ULL<<18)|(1ULL<<6),.mode=GPIO_MODE_INPUT,.pull_up_en=GPIO_PULLUP_ENABLE};
    ESP_ERROR_CHECK(gpio_config(&pins));vTaskDelay(pdMS_TO_TICKS(10));
    int idbits=gpio_get_level(14)|(gpio_get_level(18)<<1)|(gpio_get_level(6)<<2);
    if(idbits!=0 && idbits!=4) {ESP_LOGE(TAG,"Unexpected panel ID pins=%d; check RGB cable",idbits);abort();}
    panel_id=idbits==4?0x4384:0x4342;
    width=idbits==4?800:480;height=idbits==4?480:272;
    esp_lcd_rgb_panel_config_t c={.clk_src=LCD_CLK_SRC_DEFAULT,.data_width=16,.bits_per_pixel=16,
        .num_fbs=1,.dma_burst_size=64,.bounce_buffer_size_px=width*10,
        .hsync_gpio_num=-1,.vsync_gpio_num=-1,.de_gpio_num=4,.pclk_gpio_num=5,.disp_gpio_num=-1,
        .data_gpio_nums={17,16,15,7,6,10,9,46,3,8,18,45,48,47,21,14},.flags.fb_in_psram=true,
        .timings={.pclk_hz=idbits==4?18000000:9000000,.h_res=width,.v_res=height,
            .hsync_pulse_width=idbits==4?48:1,.hsync_back_porch=idbits==4?88:40,.hsync_front_porch=idbits==4?40:5,
            .vsync_pulse_width=idbits==4?3:1,.vsync_back_porch=idbits==4?32:8,.vsync_front_porch=idbits==4?13:8,
            .flags.pclk_active_neg=true}};
    ESP_ERROR_CHECK(esp_lcd_new_rgb_panel(&c,&panel));
    ESP_ERROR_CHECK(esp_lcd_panel_reset(panel));ESP_ERROR_CHECK(esp_lcd_panel_init(panel));
    ESP_ERROR_CHECK(esp_lcd_rgb_panel_get_frame_buffer(panel,1,(void **)&framebuffer));
    memset(framebuffer,0,width*height*2);ex_pin(BOARD_EXPANDER_LCD_BL_MASK,true);
    ESP_LOGI(TAG,"RGB READY panel=0x%04X size=%dx%d PSRAM=%u",panel_id,width,height,(unsigned)heap_caps_get_free_size(MALLOC_CAP_SPIRAM));
    bus_init(1,39,38);
    gpio_config_t irq={.pin_bit_mask=1ULL<<40,.mode=GPIO_MODE_INPUT};ESP_ERROR_CHECK(gpio_config(&irq));
    ex_pin(BOARD_EXPANDER_TOUCH_RESET_MASK,false);vTaskDelay(pdMS_TO_TICKS(100));ex_pin(BOARD_EXPANDER_TOUCH_RESET_MASK,true);vTaskDelay(pdMS_TO_TICKS(200));
    if(gt_read(0x8140,(uint8_t*)touch_id,4)!=ESP_OK) {touch_addr=0x5d;ESP_ERROR_CHECK(gt_read(0x8140,(uint8_t*)touch_id,4));}
    touch_id[4]=0;ESP_LOGI(TAG,"TOUCH READY id=%s addr=0x%02x",touch_id,touch_addr);
    ESP_ERROR_CHECK(gt_write(0x8040,2));vTaskDelay(pdMS_TO_TICKS(10));ESP_ERROR_CHECK(gt_write(0x8040,0));
    lv_init();
#define LVGL_DRAW_LINES 10
    const size_t draw_pixels = (size_t)width * LVGL_DRAW_LINES;
    const size_t draw_bytes = draw_pixels * sizeof(lv_color_t);
    ESP_LOGI(TAG,
        "LVGL draw alloc begin lines=%d bytes=%u internal_free=%u internal_largest=%u psram_free=%u psram_largest=%u",
        LVGL_DRAW_LINES,
        (unsigned)draw_bytes,
        (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT),
        (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT),
        (unsigned)heap_caps_get_free_size(MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT),
        (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT));
    lv_color_t *a = heap_caps_malloc(draw_bytes, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
    lv_color_t *b2 = heap_caps_malloc(draw_bytes, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    ESP_LOGI(TAG,
        "LVGL draw alloc done internal=%p psram=%p internal_largest=%u psram_largest=%u",
        a,
        b2,
        (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT),
        (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT));
    assert(a && b2);
    static lv_disp_draw_buf_t buf;
    ESP_LOGI(TAG,"LVGL draw buf init begin");
    lv_disp_draw_buf_init(&buf, a, b2, draw_pixels);
    ESP_LOGI(TAG,"LVGL draw buf init done");
    static lv_disp_drv_t dd;lv_disp_drv_init(&dd);dd.hor_res=width;dd.ver_res=height;dd.draw_buf=&buf;dd.flush_cb=flush;lv_disp_drv_register(&dd);
    ESP_LOGI(TAG,"LVGL display register done");
    static lv_indev_drv_t id;lv_indev_drv_init(&id);id.type=LV_INDEV_TYPE_POINTER;id.read_cb=touch_read;
    lv_indev_t *input = lv_indev_drv_register(&id);
    assert(input && id.read_timer);
    /* The default 30 ms poll can skip a short swipe's only intermediate
     * pressed coordinate. Use a 16 ms period for this touch device alone;
     * busy-loop stalls still need separate on-board measurement. */
    lv_timer_set_period(id.read_timer, 16);
    ESP_LOGI(TAG,"LVGL input register done poll_ms=16");
    esp_timer_handle_t timer;esp_timer_create_args_t args={.callback=tick,.name="lv_tick"};
    ESP_ERROR_CHECK(esp_timer_create(&args,&timer));
    ESP_LOGI(TAG,"LVGL tick timer create done");
    ESP_ERROR_CHECK(esp_timer_start_periodic(timer,2000));
    ESP_LOGI(TAG,"LVGL tick timer start done");
}
int board_width(void){return width;}
int board_height(void){return height;}
uint16_t board_panel_id(void){return panel_id;}
const char *board_touch_id(void){return touch_id;}
uint32_t board_touch_count(void){return touch_count;}
uint32_t board_frames(void){return frame_count;}
uint16_t *board_framebuffer(void){return framebuffer;}
void board_inject_touch(int x,int y,bool down){inject_x=x;inject_y=y;inject_down=down;injected=true;}
