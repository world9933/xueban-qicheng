#include "game.h"
#include "ui.h"
#include "storage.h"
#include "board.h"
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include "driver/uart.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "esp_heap_caps.h"
#include "esp_system.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"

static Game current;
static bool render_pending,storage_ready;
static int64_t release_at;
static int tap_x,tap_y;
static const char *TAG="studypal";
static void status(void){
    printf("STATE {\"revision\":%lu,\"scene\":%u,\"active\":%u,\"stage\":%u,\"x\":%u,\"y\":%u,\"completed\":%u,\"reserve\":%lu,\"allocated\":%lu,\"credit\":%lu,\"consumed\":%lu,\"cargo\":[%u,%u,%u],\"inventory\":[%u,%u,%u],\"collections\":%u,\"claimed\":%u,\"wires\":[%u,%u,%u,%u,%u,%u],\"phase\":%u,\"focus\":%lu,\"touches\":%lu,\"frames\":%lu,\"width\":%d,\"height\":%d,\"storage\":%s}\n",
        (unsigned long)current.revision,current.scene,current.active,current.stage,current.x,current.y,current.completed,
        (unsigned long)current.reserve,(unsigned long)current.allocated,(unsigned long)current.total_credit,(unsigned long)current.consumed,
        current.cargo[0],current.cargo[1],current.cargo[2],current.inventory[0],current.inventory[1],current.inventory[2],current.collections,current.claimed,
        current.wires[0],current.wires[1],current.wires[2],current.wires[3],current.wires[4],current.wires[5],current.focus_phase,(unsigned long)current.focus_seconds,
        (unsigned long)board_touch_count(),(unsigned long)board_frames(),board_width(),board_height(),storage_ready?"true":"false");
    fflush(stdout);
}
static void on_action(Action a,int arg){
    Game next=current;bool accepted=game_apply(&next,a,arg);
    if(!storage_ready){ESP_LOGE(TAG,"Save unavailable; action refused");return;}
    if(accepted){
        esp_err_t e=storage_save(&next);
        if(e!=ESP_OK){snprintf(current.message,sizeof(current.message),"存档失败，本次操作未提交。请查看串口。%s",esp_err_to_name(e));ESP_LOGE(TAG,"SAVE_FAILED %s",esp_err_to_name(e));render_pending=true;return;}
        current=next;
    }else snprintf(current.message,sizeof(current.message),"%s",next.message);
    render_pending=true;
    ESP_LOGI(TAG,"ACTION %d arg=%d accepted=%d scene=%d revision=%lu",a,arg,accepted,current.scene,(unsigned long)current.revision);
}
static void dump_row(int y){
    if(y<0||y>=board_height()){printf("ROW_ERROR\n");return;}
    uint16_t *p=board_framebuffer()+y*board_width();
    printf("ROW %d ",y);
    for(int x=0;x<board_width();){int count=1;while(x+count<board_width()&&p[x+count]==p[x])count++;printf("%04x%04x",count,p[x]);x+=count;}
    printf("\n");fflush(stdout);
}
static void command(char *line){
    int a=0,b=0;
    if(!strcmp(line,"status"))status();
    else if(!strcmp(line,"hits"))ui_dump_hitboxes();
    else if(sscanf(line,"tap %d %d",&a,&b)==2){tap_x=a;tap_y=b;board_inject_touch(a,b,true);release_at=esp_timer_get_time()+100000;printf("TAP_ACCEPTED\n");}
    else if(sscanf(line,"act %d %d",&a,&b)>=1&&!strncmp(line,"act ",4)){on_action((Action)a,b);}
    else if(sscanf(line,"row %d",&a)==1)dump_row(a);
    else if(!strcmp(line,"selftest"))game_selftest();
    else if(!strcmp(line,"qa_begin")){esp_err_t e=storage_qa_begin(&current);printf("QA_BEGIN %s\n",esp_err_to_name(e));render_pending=e==ESP_OK;}
    else if(!strcmp(line,"qa_end")){esp_err_t e=storage_qa_end(&current);printf("QA_END %s\n",esp_err_to_name(e));render_pending=e==ESP_OK;}
    else if(!strcmp(line,"qa_resume")){esp_err_t e=storage_qa_resume(&current);printf("QA_RESUME %s\n",esp_err_to_name(e));render_pending=e==ESP_OK;}
    else if(!strcmp(line,"reboot")){printf("REBOOTING\n");fflush(stdout);esp_restart();}
    else printf("COMMANDS status hits tap x y row y selftest reboot\n");
}
void app_main(void){
    int failures=game_selftest();if(failures){ESP_LOGE(TAG,"Game self-test failed: %d",failures);return;}
    board_init();
    esp_err_t e=storage_init(&current);storage_ready=e==ESP_OK;
    if(!storage_ready){game_new(&current);snprintf(current.message,sizeof(current.message),"存档无法读取，未覆盖原数据：%s",esp_err_to_name(e));ESP_LOGE(TAG,"STORAGE_INIT %s",esp_err_to_name(e));}
    ui_init(on_action);ui_render(&current);
    ESP_ERROR_CHECK(uart_driver_install(UART_NUM_0,2048,0,0,NULL,0));
    ESP_LOGI(TAG,"UI_READY studypal-touch v1 LVGL=%d.%d.%d panel=0x%04x touch=%s no-TF no-physical-keys",LVGL_VERSION_MAJOR,LVGL_VERSION_MINOR,LVGL_VERSION_PATCH,board_panel_id(),board_touch_id());
    status();
    char line[128];int used=0;int64_t tick=esp_timer_get_time(),heartbeat=tick;
    while(1){
        char ch;while(uart_read_bytes(0,&ch,1,0)>0){if(ch=='\r'||ch=='\n'){if(used){line[used]=0;command(line);used=0;}}else if(used<(int)sizeof(line)-1)line[used++]=ch;}
        int64_t now=esp_timer_get_time();
        if(release_at&&now>=release_at){board_inject_touch(tap_x,tap_y,false);release_at=0;}
        lv_timer_handler();
        if(render_pending){ui_render(&current);render_pending=false;status();}
        if(now-tick>=1000000){
            unsigned elapsed=(now-tick)/1000000;tick+=elapsed*1000000;
            if(current.focus_phase==1){Game next=current;game_apply(&next,ACT_TICK,elapsed);
                if(next.scene!=current.scene||next.focus_seconds/30!=current.focus_seconds/30){if(storage_save(&next)==ESP_OK){bool changed=next.scene!=current.scene;current=next;if(changed)render_pending=true;}}
                else current=next;
                ui_focus_refresh(&current);
            }
        }
        if(now-heartbeat>=10000000){heartbeat=now;ESP_LOGI(TAG,"HEALTH frames=%lu physical_touches=%lu heap=%u psram=%u",(unsigned long)board_frames(),(unsigned long)board_touch_count(),(unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL),(unsigned)heap_caps_get_free_size(MALLOC_CAP_SPIRAM));}
        vTaskDelay(pdMS_TO_TICKS(5));
    }
}
