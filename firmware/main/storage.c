#include "storage.h"
#include "nvs.h"
#include "nvs_flash.h"
#include "esp_log.h"
#include <string.h>
#include <stdio.h>
static nvs_handle_t handle;
static nvs_handle_t qa_handle;
static bool qa_mode;
static esp_err_t restore(Game *g){
    size_t len=sizeof(*g);esp_err_t e=nvs_get_blob(handle,"snapshot",g,&len);
    if(e!=ESP_OK||len!=sizeof(*g)||!game_valid(g))return ESP_ERR_INVALID_STATE;
    if(g->focus_phase==1){g->focus_phase=2;g->scene=FOCUS;}
    return ESP_OK;
}
esp_err_t storage_init(Game *g){
    esp_err_t e=nvs_flash_init_partition("save");if(e!=ESP_OK)return e;
    e=nvs_open_from_partition("save","touch_game",NVS_READWRITE,&handle);if(e!=ESP_OK)return e;
    size_t len=sizeof(*g);e=nvs_get_blob(handle,"snapshot",g,&len);
    if(e==ESP_ERR_NVS_NOT_FOUND){game_new(g);return storage_save(g);}
    if(e!=ESP_OK||len!=sizeof(*g)||!game_valid(g))return ESP_ERR_INVALID_STATE;
    if(g->focus_phase==1){g->focus_phase=2;g->scene=FOCUS;snprintf(g->message,sizeof(g->message),"已恢复存档。专注暂停中，关机期间不补算时间。");}
    ESP_LOGI("save","RESTORED revision=%lu scene=%d active=%d",(unsigned long)g->revision,g->scene,g->active);
    return ESP_OK;
}
esp_err_t storage_save(const Game *g){
    if(!game_valid(g))return ESP_ERR_INVALID_ARG;
    nvs_handle_t h=qa_mode?qa_handle:handle;
    esp_err_t e=nvs_set_blob(h,"snapshot",g,sizeof(*g));if(e==ESP_OK)e=nvs_commit(h);
    return e;
}
/* Diagnostics use a separate namespace; reboot always restores the player's slot. */
esp_err_t storage_qa_begin(Game *g){
    esp_err_t e=ESP_OK;
    if(!qa_handle)e=nvs_open_from_partition("save","qa_game",NVS_READWRITE,&qa_handle);
    if(e!=ESP_OK)return e;
    Game fresh;game_new(&fresh);qa_mode=true;e=storage_save(&fresh);
    if(e==ESP_OK)*g=fresh;else qa_mode=false;
    return e;
}
esp_err_t storage_qa_end(Game *g){
    Game restored;esp_err_t e=restore(&restored);
    if(e==ESP_OK){qa_mode=false;*g=restored;}
    return e;
}
esp_err_t storage_qa_resume(Game *g){
    esp_err_t e=ESP_OK;
    if(!qa_handle)e=nvs_open_from_partition("save","qa_game",NVS_READWRITE,&qa_handle);
    if(e!=ESP_OK)return e;
    Game restored;size_t len=sizeof(restored);
    e=nvs_get_blob(qa_handle,"snapshot",&restored,&len);
    if(e!=ESP_OK||len!=sizeof(restored)||!game_valid(&restored))return ESP_ERR_INVALID_STATE;
    qa_mode=true;*g=restored;return ESP_OK;
}
