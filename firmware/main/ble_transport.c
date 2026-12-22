#include "ble_transport.h"
#include "focus_protocol.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "host/ble_hs.h"
#include "host/util/util.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"
#include "nvs_flash.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>

/* ESP-IDF 5.4 exposes this in host/src/ble_gatt_priv.h, not ble_gatt.h.
 * It protects the generated CCC descriptor as well as our RX attribute. */
void ble_gatts_set_clt_cfg_perm_flags(uint8_t flags);

static const char *TAG="focus_ble";
static const ble_uuid128_t svc=BLE_UUID128_INIT(0x40,0x3e,0x5f,0xb1,0x20,0x98,0x18,0x9a,0x27,0x4c,0xb6,0x79,0x01,0x00,0xc8,0x6d);
static const ble_uuid128_t rx_uuid=BLE_UUID128_INIT(0x40,0x3e,0x5f,0xb1,0x20,0x98,0x18,0x9a,0x27,0x4c,0xb6,0x79,0x02,0x00,0xc8,0x6d);
static const ble_uuid128_t tx_uuid=BLE_UUID128_INIT(0x40,0x3e,0x5f,0xb1,0x20,0x98,0x18,0x9a,0x27,0x4c,0xb6,0x79,0x03,0x00,0xc8,0x6d);
static uint16_t tx_handle;static uint8_t addr_type;static char name[32];
static atomic_uint connection=BLE_HS_CONN_HANDLE_NONE,generation=0;
static atomic_bool encrypted=false,subscribed=false;
static QueueHandle_t incoming;
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
static atomic_uint test_pages;
static atomic_uint test_errors;
#define BLE_TEST_ERROR() ((void)atomic_fetch_add(&test_errors, 1U))
#else
#define BLE_TEST_ERROR() ((void)0)
#endif
typedef struct { uint8_t *bytes;size_t length;unsigned generation; } message_t;
static struct {uint32_t seq,total;uint16_t count,received;size_t bytes;int64_t start;uint8_t *part[1024];uint16_t size[1024];bool active;} assembly;
static void reset_rx(void){for(int i=0;i<1024;i++){free(assembly.part[i]);assembly.part[i]=NULL;}memset(&assembly,0,sizeof(assembly));}
static uint16_t u16(const uint8_t *p){return p[0]|((uint16_t)p[1]<<8);}static uint32_t u32(const uint8_t *p){return u16(p)|((uint32_t)u16(p+2)<<16);}
static void put16(uint8_t *p,uint16_t v){p[0]=v;p[1]=v>>8;}static void put32(uint8_t *p,uint32_t v){put16(p,v);put16(p+2,v>>16);}
static int receive(uint16_t conn,uint16_t attr,struct ble_gatt_access_ctxt *ctx,void *arg){
    (void)attr;(void)arg;
    if(!atomic_load(&encrypted))return BLE_ATT_ERR_INSUFFICIENT_ENC;
    if(ctx->op!=BLE_GATT_ACCESS_OP_WRITE_CHR)return BLE_ATT_ERR_READ_NOT_PERMITTED;
    size_t n=OS_MBUF_PKTLEN(ctx->om);if(n<=12||n>ble_att_mtu(conn)-3||n>514)return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
    uint8_t frame[514];if(os_mbuf_copydata(ctx->om,0,n,frame))return BLE_ATT_ERR_UNLIKELY;
    uint32_t seq=u32(frame),total=u32(frame+8);uint16_t index=u16(frame+4),count=u16(frame+6);size_t length=n-12;
    if(!count||count>1024||index>=count||!total||total>8192||count>total)return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
    if(assembly.active&&esp_timer_get_time()-assembly.start>=10000000)reset_rx();
    if(!assembly.active){assembly.active=true;assembly.start=esp_timer_get_time();assembly.seq=seq;assembly.total=total;assembly.count=count;}
    if(assembly.seq!=seq)return BLE_ATT_ERR_INSUFFICIENT_RES;
    if(assembly.total!=total||assembly.count!=count){reset_rx();return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;}
    if(assembly.part[index]){if(assembly.size[index]==length&&!memcmp(assembly.part[index],frame+12,length))return 0;reset_rx();return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;}
    if(assembly.bytes+length>total){reset_rx();return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;}
    assembly.part[index]=malloc(length);if(!assembly.part[index]){reset_rx();return BLE_ATT_ERR_INSUFFICIENT_RES;}
    memcpy(assembly.part[index],frame+12,length);assembly.size[index]=length;assembly.received++;assembly.bytes+=length;
    if(assembly.received==count){
        if(assembly.bytes!=total){reset_rx();return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;}
        message_t msg={.bytes=malloc(total),.length=total,.generation=atomic_load(&generation)};if(!msg.bytes){reset_rx();return BLE_ATT_ERR_INSUFFICIENT_RES;}
        size_t offset=0;for(int i=0;i<count;i++){memcpy(msg.bytes+offset,assembly.part[i],assembly.size[i]);offset+=assembly.size[i];}reset_rx();
        if(xQueueSend(incoming,&msg,0)!=pdTRUE){BLE_TEST_ERROR();free(msg.bytes);return BLE_ATT_ERR_INSUFFICIENT_RES;}
    }return 0;
}
static int tx_access(uint16_t conn,uint16_t attr,struct ble_gatt_access_ctxt *ctx,void *arg){(void)conn;(void)attr;(void)ctx;(void)arg;return BLE_ATT_ERR_READ_NOT_PERMITTED;}
static const struct ble_gatt_svc_def services[]={
    {.type=BLE_GATT_SVC_TYPE_PRIMARY,.uuid=&svc.u,.characteristics=(struct ble_gatt_chr_def[]){
        {.uuid=&rx_uuid.u,.access_cb=receive,.flags=BLE_GATT_CHR_F_WRITE|BLE_GATT_CHR_F_WRITE_ENC},
        {.uuid=&tx_uuid.u,.access_cb=tx_access,.flags=BLE_GATT_CHR_F_NOTIFY|BLE_GATT_CHR_F_READ_ENC,.val_handle=&tx_handle},
        {0}}}, {0}};
static int gap_event(struct ble_gap_event *event,void *arg);
static void advertise(void){
    struct ble_hs_adv_fields fields={0};fields.flags=BLE_HS_ADV_F_DISC_GEN|BLE_HS_ADV_F_BREDR_UNSUP;fields.uuids128=(ble_uuid128_t *)&svc;fields.num_uuids128=1;fields.uuids128_is_complete=1;
    int rc=ble_gap_adv_set_fields(&fields);if(rc){ESP_LOGE(TAG,"adv fields %d",rc);return;}
    struct ble_hs_adv_fields scan={0};scan.name=(uint8_t *)name;scan.name_len=strlen(name);scan.name_is_complete=1;rc=ble_gap_adv_rsp_set_fields(&scan);if(rc)return;
    struct ble_gap_adv_params params={0};params.conn_mode=BLE_GAP_CONN_MODE_UND;params.disc_mode=BLE_GAP_DISC_MODE_GEN;
    rc=ble_gap_adv_start(addr_type,NULL,BLE_HS_FOREVER,&params,gap_event,NULL);ESP_LOGI(TAG,"ADVERTISING name=%s rc=%d",name,rc);
}
static int gap_event(struct ble_gap_event *e,void *arg){
    (void)arg;struct ble_gap_conn_desc desc;
    switch(e->type){
    case BLE_GAP_EVENT_CONNECT:
        if(e->connect.status){advertise();break;}atomic_store(&encrypted,false);atomic_store(&subscribed,false);atomic_store(&connection,e->connect.conn_handle);atomic_fetch_add(&generation,1);reset_rx();ble_gap_security_initiate(e->connect.conn_handle);break;
    case BLE_GAP_EVENT_DISCONNECT:
        atomic_store(&encrypted,false);atomic_store(&subscribed,false);atomic_store(&connection,BLE_HS_CONN_HANDLE_NONE);atomic_fetch_add(&generation,1);reset_rx();advertise();break;
    case BLE_GAP_EVENT_ENC_CHANGE:
        if(!ble_gap_conn_find(e->enc_change.conn_handle,&desc)){atomic_store(&encrypted,desc.sec_state.encrypted);ESP_LOGI(TAG,"SECURITY encrypted=%d bonded=%d",desc.sec_state.encrypted,desc.sec_state.bonded);}break;
    case BLE_GAP_EVENT_SUBSCRIBE:
        if(e->subscribe.attr_handle==tx_handle) { atomic_store(&subscribed,e->subscribe.cur_notify); }
        break;
    case BLE_GAP_EVENT_ADV_COMPLETE: advertise();break;
    default:break;
    }return 0;
}
static void host_sync(void){if(!ble_hs_util_ensure_addr(0)&&!ble_hs_id_infer_auto(0,&addr_type))advertise();}
static void host_task(void *arg){(void)arg;nimble_port_run();nimble_port_freertos_deinit();}
void ble_store_config_init(void);
esp_err_t focus_ble_init(const char *device_id){
    size_t n=strlen(device_id);snprintf(name,sizeof(name),"StudyPal-First-%.4s",n>=4?device_id+n-4:"0000");for(char *p=name+15;*p;p++)if(*p>='a'&&*p<='f')*p-=32;
    incoming=xQueueCreate(2,sizeof(message_t));if(!incoming)return ESP_ERR_NO_MEM;
    esp_err_t e=nvs_flash_init();if(e!=ESP_OK)return e;e=nimble_port_init();if(e!=ESP_OK)return e;
    ble_hs_cfg.sync_cb=host_sync;ble_hs_cfg.store_status_cb=ble_store_util_status_rr;ble_hs_cfg.sm_io_cap=BLE_HS_IO_NO_INPUT_OUTPUT;ble_hs_cfg.sm_bonding=1;ble_hs_cfg.sm_mitm=0;ble_hs_cfg.sm_sc=1;ble_hs_cfg.sm_our_key_dist=BLE_SM_PAIR_KEY_DIST_ENC|BLE_SM_PAIR_KEY_DIST_ID;ble_hs_cfg.sm_their_key_dist=BLE_SM_PAIR_KEY_DIST_ENC|BLE_SM_PAIR_KEY_DIST_ID;
    ble_svc_gap_init();ble_svc_gatt_init();ble_gatts_set_clt_cfg_perm_flags(BLE_ATT_F_READ|BLE_ATT_F_WRITE|BLE_ATT_F_READ_ENC|BLE_ATT_F_WRITE_ENC);
    if(ble_gatts_count_cfg(services)||ble_gatts_add_svcs(services))return ESP_FAIL;
    ble_svc_gap_device_name_set(name);ble_att_set_preferred_mtu(247);ble_store_config_init();nimble_port_freertos_init(host_task);return ESP_OK;
}
bool ble_transport_poll(void){
    static uint8_t *tx;static size_t length,offset;static uint32_t seq;static uint16_t part,parts,capacity;static unsigned tx_generation;static unsigned observed_generation=UINT32_MAX;static int64_t started;
    bool changed=false;unsigned gen=atomic_load(&generation);uint16_t conn=atomic_load(&connection);
    /* GAP callbacks only publish an atomic generation.  All connection-local
     * protocol state and response-cache mutation stays serialized here on the
     * main/UI task. */
    if(gen!=observed_generation){observed_generation=gen;focus_protocol_connection_reset();changed=true;}
    if(tx&&(gen!=tx_generation||esp_timer_get_time()-started>10000000)){free(tx);tx=NULL;}
    if(!tx){message_t msg;if(xQueueReceive(incoming,&msg,0)==pdTRUE){
        /* Re-sample immediately before dispatch.  A disconnect/reconnect may
         * have completed since the poll-level snapshot was taken; never let
         * a message from the old generation mutate the new connection. */
        unsigned dispatch_generation_before=atomic_load(&generation);
        uint16_t dispatch_connection=atomic_load(&connection);
        bool dispatch_encrypted=atomic_load(&encrypted);
        bool dispatch_subscribed=atomic_load(&subscribed);
        uint16_t dispatch_connection_after=atomic_load(&connection);
        unsigned dispatch_generation=atomic_load(&generation);
        if(msg.generation==dispatch_generation_before&&
           dispatch_generation_before==dispatch_generation&&
           dispatch_generation==gen&&
           dispatch_connection==dispatch_connection_after&&
           dispatch_connection!=BLE_HS_CONN_HANDLE_NONE&&
           dispatch_encrypted&&dispatch_subscribed){
            bool response_changed=false;
            esp_err_t protocol_error=focus_protocol_handle_json(msg.bytes,msg.length,&tx,&length,&response_changed);
            changed|=response_changed;
            if(protocol_error==ESP_OK){
                uint16_t mtu=ble_att_mtu(dispatch_connection);
                if(mtu<23||mtu>517||dispatch_generation!=atomic_load(&generation)||
                   dispatch_connection!=atomic_load(&connection)){free(tx);tx=NULL;}
                else{offset=0;part=0;seq++;capacity=mtu-15;parts=(length+capacity-1)/capacity;tx_generation=gen;started=esp_timer_get_time();}
            }else BLE_TEST_ERROR();
        }free(msg.bytes);
    }}
    for(int burst=0;tx&&burst<4;burst++){
        if(!atomic_load(&encrypted)||!atomic_load(&subscribed)||gen!=atomic_load(&generation)){free(tx);tx=NULL;break;}
        size_t chunk=length-offset;if(chunk>capacity)chunk=capacity;uint8_t frame[514];put32(frame,seq);put16(frame+4,part);put16(frame+6,parts);put32(frame+8,length);memcpy(frame+12,tx+offset,chunk);
        struct os_mbuf *om=ble_hs_mbuf_from_flat(frame,chunk+12);if(!om)break;
        int rc=ble_gatts_notify_custom(conn,tx_handle,om);if(rc){BLE_TEST_ERROR();break;}offset+=chunk;part++;
        if(offset==length){
#if CONFIG_FOCUS_PROTOCOL_TEST_UART
            atomic_fetch_add(&test_pages,1U);
#endif
            free(tx);tx=NULL;
        }
    }return changed;
}

#if CONFIG_FOCUS_PROTOCOL_TEST_UART
void ble_transport_test_get_counters(uint32_t *pages, uint32_t *errors)
{
    if (pages) *pages = atomic_load(&test_pages);
    if (errors) *errors = atomic_load(&test_errors);
}
#endif
